package studio.sculk.data

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import studio.sculk.FailureReporter
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.flatMap
import studio.sculk.map
import studio.sculk.onFailure
import java.sql.Connection
import java.sql.SQLException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark

/** Keys a transaction to the database that opened it, so transactions on two databases nest independently. */
internal class TransactionKey : CoroutineContext.Key<ActiveTransaction>

/** The connection of an open transaction, carried in the coroutine context of everything inside it. */
internal class ActiveTransaction(key: TransactionKey, val connection: Connection) : AbstractCoroutineContextElement(key) {
    // A JDBC connection is not thread-safe; coroutines launched inside one transaction take turns on it.
    val lock = Mutex()
    private val firstFailure = AtomicReference<SculkFailure?>()

    val failure: SculkFailure? get() = firstFailure.get()

    fun fail(failure: SculkFailure) {
        firstFailure.compareAndSet(null, failure)
    }
}

internal class JdbcDatabase private constructor(
    private val settings: DatabaseSettings,
    private val pool: HikariDataSource,
    private val onFailure: FailureReporter,
) : Database {
    private val dialect = settings.driver.dialect
    private val closed = AtomicBoolean()

    // One thread per connection: a coroutine reaches getConnection() only holding a permit, so with
    // permits equal to the pool size it never waits inside the pool, and no tick thread runs JDBC.
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(settings.maximumPoolSize)
    private val permits = Semaphore(settings.maximumPoolSize)
    private val transactionKey = TransactionKey()
    private val retried = AtomicLong()
    private val waiting = AtomicInteger()
    private val exhaustedWaits = AtomicLong()

    override val name: String get() = settings.name

    internal val queryTimeoutSeconds: Int = settings.queryTimeout.inWholeSeconds.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()

    override val isClosed: Boolean get() = closed.get()

    override val engine: DatabaseEngine? get() = settings.driver.engine

    override fun quote(identifier: String): String {
        EntitySchema.identifier(identifier, "identifier")
        return dialect.quote(identifier)
    }

    override suspend fun <T : Any, K : Any> repository(
        entity: KSerializer<T>,
        id: KSerializer<K>,
        table: String,
    ): SculkResult<Repository<T, K>> = repository(entity, id, table, RepositoryOptions.DEFAULT)

    override suspend fun <T : Any, K : Any> repository(
        entity: KSerializer<T>,
        id: KSerializer<K>,
        table: String,
        options: RepositoryOptions,
    ): SculkResult<Repository<T, K>> {
        val schema = EntitySchema.of(entity, id, table, options.columnNames).withIndexes(options.indexes)
        options.backfills(schema)
        val statements = Statements(dialect, schema)
        // Inside a caller's transaction the plan runs in it; rolling back there would undo the caller's work too.
        val atomic = dialect.transactionalDdl && !inTransaction()
        return withConnection("migrate table $table", write = true) { connection ->
            SchemaMigrator.migrate(connection, schema, statements, options, atomic)
        }.flatMap { plan ->
            if (plan.isRefused) return@flatMap DatabaseFailure.SchemaRefused(name, table, plan.refusals)
            plan.drift.forEach { onFailure.report(DatabaseFailure.SchemaDrift(name, it)) }
            plan.possibleRenames.forEach { rename ->
                onFailure.report(DatabaseFailure.SchemaDrift(name, rename, DatabaseFailure.SchemaDrift.Kind.POSSIBLE_RENAME))
            }
            SculkResult.success(JdbcRepository(this, schema, id, statements, dialect))
        }
    }

    override suspend fun <T : Any, K : Any> plan(
        entity: KSerializer<T>,
        id: KSerializer<K>,
        table: String,
        options: RepositoryOptions,
    ): SculkResult<SchemaPlan> {
        val schema = EntitySchema.of(entity, id, table, options.columnNames).withIndexes(options.indexes)
        options.backfills(schema)
        val statements = Statements(dialect, schema)
        return withConnection("plan table $table") { connection ->
            SchemaMigrator.plan(connection, schema, statements, options).plan
        }
    }

    override suspend fun inspect(table: String): SculkResult<TableShape?> {
        require(table.isNotBlank()) { "A table name is not blank." }
        return withConnection("inspect table $table") { connection -> SchemaMigrator.inspect(connection, table) }
    }

    override suspend fun rowCount(table: String): SculkResult<Long> {
        val sql = "SELECT COUNT(*) FROM ${quote(table)}"
        return withConnection("count $table") { connection ->
            connection.createStatement().use { statement ->
                statement.queryTimeout = queryTimeoutSeconds
                statement.executeQuery(sql).use { result ->
                    result.next()
                    result.getLong(1)
                }
            }
        }
    }

    override suspend fun renameTables(vararg renames: Pair<String, String>): SculkResult<Unit> {
        val steps = renames.toList()
        TableRenames.check(steps)
        check(dialect.transactionalDdl || !inTransaction()) {
            "${dialect.name} commits a schema change at once, so renameTables cannot run inside a transaction there."
        }
        val combined = dialect.renameTables(steps)
        if (combined == null && !dialect.transactionalDdl && steps.size > 1) {
            return SculkFailure.UnsupportedCapability(
                "atomic table renames",
                "${dialect.name} renames one table per statement and cannot roll a schema change back",
            )
        }
        val operation = "rename tables ${steps.joinToString { "${it.first} to ${it.second}" }}"
        val run = { connection: Connection ->
            val shapes = TableRenames.walk(steps, { SchemaMigrator.inspect(connection, it) }, TableRenames::moved)
            val indexes = steps.zip(shapes) { (_, to), shape -> TableRenames.indexes(dialect, shape, to) }
            val sql = if (combined != null) {
                listOf(combined) + indexes.flatten()
            } else {
                steps.zip(indexes) { (from, to), renamed -> listOf(dialect.renameTable(from, to)) + renamed }.flatten()
            }
            connection.createStatement().use { statement ->
                statement.queryTimeout = queryTimeoutSeconds
                sql.forEach(statement::execute)
            }
        }
        // On an engine whose schema changes roll back, every rename and index change commits together or not at all.
        return if (dialect.transactionalDdl) atomically(operation, run) else withConnection(operation, write = true, run)
    }

    override suspend fun migrate(scripts: List<MigrationScript>, history: String): SculkResult<MigrationReport> {
        check(currentCoroutineContext()[transactionKey] == null) {
            "migrate commits each script itself, so it cannot run inside a transaction."
        }
        MigrationPlan.checkScripts(scripts)
        val runner = MigrationRunner(dialect, name, history)
        return withConnection("migrate database $name") { connection -> runner.run(connection, scripts, pool::evictConnection) }
            .flatMap { it }
    }

    override suspend fun <R> transaction(options: TransactionOptions, block: suspend () -> R): SculkResult<R> {
        currentCoroutineContext()[transactionKey]?.let { return join(it, block) }
        return TransactionRuns.retrying(name, options, { retried.incrementAndGet() }) { deadline -> once(options, deadline, block) }
    }

    private suspend fun <R> once(options: TransactionOptions, deadline: TimeMark?, block: suspend () -> R): SculkResult<R> {
        if (isClosed) return SculkFailure.Closed("Database $name")
        if (!acquire()) return exhausted()
        try {
            // Non-cancellable so a connection taken from the pool always reaches the finally that returns it.
            val connection = when (val opened = onDispatcher("begin a transaction", NonCancellable) { begin(options) }) {
                is SculkResult.Success -> opened.value
                is SculkFailure -> return opened
            }
            try {
                return run(ActiveTransaction(transactionKey, connection), options, deadline, block)
            } finally {
                withContext(NonCancellable + dispatcher) {
                    // A connection still refusing writes must not serve the next caller.
                    if (options.readOnly) runCatching { dialect.endReadOnly(connection) }.onFailure { pool.evictConnection(connection) }
                    closeQuietly(connection)
                }
            }
        } finally {
            permits.release()
        }
    }

    private suspend fun <R> run(
        transaction: ActiveTransaction,
        options: TransactionOptions,
        deadline: TimeMark?,
        block: suspend () -> R,
    ): SculkResult<R> {
        val value = try {
            val ran = TransactionRuns.bounded(deadline) { withContext(transaction) { block() } }
            if (ran == null) {
                rollback(transaction.connection)
                return TransactionRuns.timeout(name, options)
            }
            ran.value
        } catch (cancelled: CancellationException) {
            rollback(transaction.connection)
            throw cancelled
        } catch (error: Exception) {
            rollback(transaction.connection)
            return blockFailure(error)
        }
        transaction.failure?.let { failure ->
            rollback(transaction.connection)
            return failure
        }
        // A commit that ran is reported as committed, even if the caller was cancelled meanwhile.
        return onDispatcher("commit a transaction", NonCancellable) { transaction.connection.commit() }
            .onFailure { rollback(transaction.connection) }
            .map { value }
    }

    private suspend fun <R> join(transaction: ActiveTransaction, block: suspend () -> R): SculkResult<R> {
        val value = try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return blockFailure(error).also(transaction::fail)
        }
        return transaction.failure ?: SculkResult.success(value)
    }

    override suspend fun <R> connection(block: (Connection) -> R): SculkResult<R> =
        withConnection("run a connection block on database $name", write = true) { pooled ->
            val lent = LentConnection(pooled, queryTimeoutSeconds)
            try {
                block(lent.connection)
            } finally {
                lent.end()
            }
        }

    internal suspend fun inTransaction(): Boolean = currentCoroutineContext()[transactionKey] != null

    /**
     * Runs [block] with a connection: the open transaction's when there is one, which a failure then
     * marks for rollback, or a pooled one in auto-commit otherwise. A [write] in auto-commit, once it
     * has a connection, runs to the end even if the caller is cancelled and returns its outcome: a
     * cancellation there would hide a change that committed.
     */
    internal suspend fun <R> withConnection(operation: String, write: Boolean = false, block: (Connection) -> R): SculkResult<R> {
        currentCoroutineContext()[transactionKey]?.let { transaction ->
            if (isClosed) return SculkFailure.Closed("Database $name")
            return transaction.lock.withLock { onDispatcher(operation) { block(transaction.connection) } }
                .onFailure(transaction::fail)
        }
        if (isClosed) return SculkFailure.Closed("Database $name")
        if (!acquire()) return exhausted()
        try {
            return onDispatcher(operation, if (write) NonCancellable else EmptyCoroutineContext) { pool.connection.use(block) }
        } finally {
            permits.release()
        }
    }

    /**
     * Runs [block] atomically: inside the open transaction when there is one, or in a transaction of
     * its own that commits all of it or none.
     */
    internal suspend fun <R> atomically(operation: String, block: (Connection) -> R): SculkResult<R> {
        if (currentCoroutineContext()[transactionKey] != null) return withConnection(operation, write = true, block)
        return withConnection(operation, write = true) { connection ->
            connection.autoCommit = false
            try {
                block(connection).also { connection.commit() }
            } catch (error: Throwable) {
                runCatching { connection.rollback() }.exceptionOrNull()?.let(error::addSuppressed)
                throw error
            } finally {
                runCatching { connection.autoCommit = true }
            }
        }
    }

    private suspend fun acquire(): Boolean {
        if (permits.tryAcquire()) return true
        waiting.incrementAndGet()
        try {
            return withTimeoutOrNull(settings.connectionTimeout) { permits.acquire() } != null
        } finally {
            waiting.decrementAndGet()
        }
    }

    override fun stats(): DatabaseStats {
        // The MX bean is null until the pool has started, and reads zero connections once it closed.
        val bean = pool.hikariPoolMXBean
        return DatabaseStats(
            connections = settings.maximumPoolSize,
            active = bean?.activeConnections ?: 0,
            idle = bean?.idleConnections ?: 0,
            waiting = waiting.get(),
            exhausted = exhaustedWaits.get(),
            retries = retried.get(),
        )
    }

    private fun exhausted(): SculkFailure {
        exhaustedWaits.incrementAndGet()
        return SculkFailure.Timeout(
            "Waiting for a connection to database $name",
            settings.connectionTimeout,
            hint = "All ${settings.maximumPoolSize} connections stayed busy; shorten transactions or raise maximumPoolSize.",
        )
    }

    private fun begin(options: TransactionOptions): Connection {
        val connection = pool.connection
        try {
            options.isolation?.let { connection.transactionIsolation = dialect.isolationLevel(it) }
            connection.autoCommit = false
            if (options.readOnly) dialect.beginReadOnly(connection)
        } catch (error: SQLException) {
            closeQuietly(connection)
            throw error
        }
        return connection
    }

    private suspend fun rollback(connection: Connection) {
        withContext(NonCancellable + dispatcher) { runCatching { connection.rollback() } }
    }

    // Restores auto-commit so the pool hands the connection out clean; the pool resets it too.
    private fun closeQuietly(connection: Connection) {
        runCatching { connection.autoCommit = true }
        runCatching { connection.close() }
    }

    private suspend fun <R> onDispatcher(
        operation: String,
        context: CoroutineContext = EmptyCoroutineContext,
        block: () -> R,
    ): SculkResult<R> = try {
        // Two steps: returning from the dispatcher to a cancelled caller throws, unless that return
        // lands in [context] first, so a NonCancellable block's result reaches the caller.
        SculkResult.success(withContext(context) { withContext(dispatcher) { block() } })
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        failureOf(operation, error)
    }

    // A block that throws is the caller's code failing, not a statement.
    private fun blockFailure(error: Exception): SculkFailure =
        (error as? SculkFailureException)?.failure ?: SculkFailure.OperationFailed("run a transaction on database $name", error)

    private fun failureOf(operation: String, error: Exception): SculkFailure = when {
        error is RowException -> SculkFailure.InvalidInput(error.column, error.expected, error.received, error.hint)
        error is TableRenames.Refused -> error.failure
        error is SQLException && dialect.isConstraintViolation(error) -> DatabaseFailure.ConstraintViolated(name, operation, error)
        error is SQLException && dialect.isConflict(error) -> DatabaseFailure.Conflict(name, operation, error)
        isClosed -> SculkFailure.Closed("Database $name")
        else -> DatabaseFailure.QueryFailed(name, operation, error)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // Hikari aborts running statements and waits for them, about ten seconds at worst. A scope may
        // close on a tick thread, so it waits at most CLOSE_WAIT and the pool finishes closing behind it.
        val closer = Thread({ pool.close() }, "sculk-db-close-$name").apply {
            isDaemon = true
            start()
        }
        closer.join(CLOSE_WAIT.inWholeMilliseconds)
        if (closer.isAlive) {
            onFailure.report(
                SculkFailure.Timeout("Closing database $name", CLOSE_WAIT, hint = "The pool finishes closing in the background."),
            )
        }
    }

    override fun toString(): String = "Database($name, ${dialect.name}${if (isClosed) ", closed" else ""})"

    companion object {
        private val CLOSE_WAIT = 5.seconds

        suspend fun open(settings: DatabaseSettings, scope: ResourceScope, onFailure: FailureReporter): SculkResult<Database> {
            val prepared = settings.driver.prepare(settings)
            val loader = prepared.driver.javaClass.classLoader
            val driverFound = runCatching { Class.forName(prepared.driver.driverClassName, false, loader) }.isSuccess
            if (!driverFound) {
                return SculkFailure.MissingIntegration(
                    prepared.driver.library,
                    hint = "Add ${prepared.driver.library} to the plugin's libraries or the server; Sculk bundles no driver.",
                )
            }
            // Non-cancellable so a pool that was built is always either returned or closed.
            val pool = try {
                withContext(NonCancellable + Dispatchers.IO) { withContextClassLoader(loader) { HikariDataSource(hikariConfig(prepared)) } }
            } catch (error: Exception) {
                return DatabaseFailure.ConnectionFailed(prepared.name, error.cause ?: error)
            }
            if (!currentCoroutineContext().isActive) {
                withContext(NonCancellable + Dispatchers.IO) { pool.close() }
                currentCoroutineContext().ensureActive()
            }
            return SculkResult.success(scope.own(JdbcDatabase(prepared, pool, onFailure)))
        }

        private fun hikariConfig(settings: DatabaseSettings): HikariConfig = HikariConfig().apply {
            poolName = "sculk-${settings.name}"
            driverClassName = settings.driver.driverClassName
            jdbcUrl = settings.url
            username = settings.username
            password = settings.password?.reveal()
            maximumPoolSize = settings.maximumPoolSize
            minimumIdle = settings.maximumPoolSize
            connectionTimeout = settings.connectionTimeout.inWholeMilliseconds
            idleTimeout = settings.idleTimeout.inWholeMilliseconds
            maxLifetime = settings.maxLifetime.inWholeMilliseconds
            settings.properties.forEach { (key, value) -> addDataSourceProperty(key, value) }
        }

        // HikariCP loads the driver through the context class loader; on Paper that is not the plugin's.
        private inline fun <R> withContextClassLoader(loader: ClassLoader?, block: () -> R): R {
            val thread = Thread.currentThread()
            val previous = thread.contextClassLoader
            thread.contextClassLoader = loader
            try {
                return block()
            } finally {
                thread.contextClassLoader = previous
            }
        }
    }
}
