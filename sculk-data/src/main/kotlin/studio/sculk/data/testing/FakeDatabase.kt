package studio.sculk.data.testing

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.data.ColumnShape
import studio.sculk.data.ColumnType
import studio.sculk.data.Database
import studio.sculk.data.DatabaseEngine
import studio.sculk.data.DatabaseFailure
import studio.sculk.data.DatabaseStats
import studio.sculk.data.EntitySchema
import studio.sculk.data.HistoryRow
import studio.sculk.data.IndexShape
import studio.sculk.data.MigrationPlan
import studio.sculk.data.MigrationReport
import studio.sculk.data.MigrationScript
import studio.sculk.data.Repository
import studio.sculk.data.RepositoryOptions
import studio.sculk.data.Row
import studio.sculk.data.RowException
import studio.sculk.data.SchemaIndex
import studio.sculk.data.SchemaMode
import studio.sculk.data.SchemaPlan
import studio.sculk.data.TableRenames
import studio.sculk.data.TableShape
import studio.sculk.data.TransactionOptions
import studio.sculk.data.TransactionRuns
import studio.sculk.data.withinOrNot
import studio.sculk.flatMap
import studio.sculk.map
import studio.sculk.testing.Faults
import studio.sculk.time.SculkClock
import java.sql.Connection
import java.sql.SQLException
import java.sql.SQLIntegrityConstraintViolationException
import java.sql.Types
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark

/**
 * A [Database] in memory, for tests of code that uses repositories, without a database server.
 * Entities map, encode and decode exactly as on a real engine and fail the same way: a taken key or
 * values a unique [studio.sculk.data.TableIndex] already holds are [DatabaseFailure.ConstraintViolated],
 * a text key or indexed text over 255 characters is [SculkFailure.InvalidInput], a closed database is
 * [SculkFailure.Closed]. A unique index declared over rows that already repeat fails the repository.
 * Transactions commit or roll back as [Database.transaction] describes, one at a time.
 *
 * Queries match, sort and page as on tables Sculk creates, with text by code point, nulls first ascending and `ne`
 * matching null columns; rows that tie on every sort key keep insertion order, where an engine's is
 * arbitrary. Generated keys count up from the largest key used and are never reused.
 *
 * A table takes the shape of the first repository opened on it, so it never differs from its entity:
 * [inspect] reports that shape, [plan] has no statements, and a [studio.sculk.data.SchemaMode.STRICT]
 * repository is refused only for an index the table lacks. Tables of another shape, such as one
 * another program created, are tested on a real engine.
 *
 * It has no isolation to model: a repository call from outside the open transaction throws
 * [IllegalStateException], as does mapping two different entities, or one entity under two
 * [studio.sculk.data.ColumnNaming]s, onto one table. It has no SQL:
 * [migrate] checks and records versions and checksums exactly as an engine does but runs no
 * statement, so what a script does, additive migration, column types and engine collations are
 * tested on a real engine. Migration history is stamped with [clock]. [engine] is what [Database.engine] reports,
 * none by default; pass the engine the code under test branches on. As [DatabaseEngine.MYSQL] or
 * [DatabaseEngine.MARIADB] it refuses, as they do, to open a repository inside a transaction when its
 * table or an index of it is not there yet. Thread-safe.
 */
@SculkExperimental
public class FakeDatabase(
    override val name: String = "fake",
    private val clock: SculkClock = SculkClock.SYSTEM,
    override val engine: DatabaseEngine? = null,
) : Database {
    /**
     * Faults to inject. Operations are named `begin a transaction`, `read from <table>`,
     * `count <table>`, `insert into <table>`, `upsert into <table>`, `update <table>` and
     * `delete from <table>`. [Faults.Kind.FAIL] returns the failure given; [Faults.Kind.TIME_OUT]
     * returns the [SculkFailure.Timeout] a statement past `DatabaseSettings.queryTimeout` gives, at once.
     * Inside a transaction either fails the transaction, as a failed statement does. A database never
     * loses a statement silently, so it refuses [Faults.Kind.DROP].
     */
    public val faults: Faults = Faults(
        "FakeDatabase",
        mapOf(Faults.Kind.DROP to "a database never loses a statement silently; fail it or time it out instead"),
    )

    private val closed = AtomicBoolean()
    private val tables = ConcurrentHashMap<String, FakeTable>()
    private val transactions = Mutex()
    private val key = FakeTransactionKey()
    private val open = AtomicReference<FakeTransaction?>()
    private val migrations = Mutex()
    private val histories = HashMap<String, MutableList<HistoryRow>>()
    private val retried = AtomicLong()
    private val waiting = AtomicInteger()

    private val commitsSchemaChanges = engine == DatabaseEngine.MYSQL || engine == DatabaseEngine.MARIADB

    override val isClosed: Boolean get() = closed.get()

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
        if (isClosed) return refuse(SculkFailure.Closed("Database $name"))
        if (inTransaction() && commitsSchemaChanges && tables[table.lowercase()]?.missing(schema.indexes)?.isEmpty() != true) {
            val reason = "$table needs a schema change, which $engine commits at once, so it cannot be opened inside a transaction."
            return refuse(DatabaseFailure.SchemaRefused(name, table, listOf(reason)))
        }
        val stored = tables.computeIfAbsent(table.lowercase()) { FakeTable(entity.descriptor.serialName, schema) }
        checkModelled(stored, schema)
        if (options.schema == SchemaMode.STRICT) {
            val missing = stored.missing(schema.indexes)
            if (missing.isNotEmpty()) {
                val reasons = missing.map { "$table has no index ${it.name} over ${it.columns.map { column -> column.stored }}." }
                return refuse(DatabaseFailure.SchemaRefused(name, table, reasons))
            }
        }
        try {
            stored.index(schema.indexes)
        } catch (duplicates: SQLException) {
            return refuse(DatabaseFailure.ConstraintViolated(name, "migrate table $table", duplicates))
        }
        return SculkResult.success(FakeRepository(this, schema, id, stored))
    }

    override suspend fun <T : Any, K : Any> plan(
        entity: KSerializer<T>,
        id: KSerializer<K>,
        table: String,
        options: RepositoryOptions,
    ): SculkResult<SchemaPlan> {
        val schema = EntitySchema.of(entity, id, table, options.columnNames).withIndexes(options.indexes)
        options.backfills(schema)
        if (isClosed) return SculkFailure.Closed("Database $name")
        val stored = tables[table.lowercase()]
            ?: return SculkResult.success(
                SchemaPlan(table, true, emptyList(), schema.indexes.map { it.name }, emptyList(), emptyList(), emptyList()),
            )
        checkModelled(stored, schema)
        val missing = stored.missing(schema.indexes)
        val strict = options.schema == SchemaMode.STRICT
        val refusals = if (strict) {
            missing.map {
                "$table has no index ${it.name} over ${it.columns.map { column -> column.stored }}."
            }
        } else {
            emptyList()
        }
        val created = if (strict) emptyList() else missing.map { it.name }
        return SculkResult.success(SchemaPlan(table, false, emptyList(), created, emptyList(), emptyList(), refusals))
    }

    override suspend fun inspect(table: String): SculkResult<TableShape?> {
        require(table.isNotBlank()) { "A table name is not blank." }
        if (isClosed) return SculkFailure.Closed("Database $name")
        return SculkResult.success(tables[table.lowercase()]?.shape())
    }

    override suspend fun rowCount(table: String): SculkResult<Long> {
        EntitySchema.identifier(table, "identifier")
        return access("count $table") {
            val stored = tables[table.lowercase()] ?: throw IllegalStateException("There is no table $table.")
            stored.read { it.size.toLong() }
        }
    }

    /**
     * Renames tables as [Database.renameTables] does, all or none. A schema change does not roll back
     * here, so it throws [IllegalStateException] inside [transaction]; test that on a real engine. A
     * repository opened before a rename fails with [DatabaseFailure.QueryFailed] naming the old table.
     */
    override suspend fun renameTables(vararg renames: Pair<String, String>): SculkResult<Unit> {
        val steps = renames.toList()
        TableRenames.check(steps)
        check(currentCoroutineContext()[key] == null) {
            "FakeDatabase cannot roll a table rename back with its transaction; rename outside one, or test that on a real engine."
        }
        if (isClosed) return SculkFailure.Closed("Database $name")
        return access("rename tables") {
            synchronized(tables) {
                try {
                    TableRenames.walk(steps, { tables[it.lowercase()] }, { table, _ -> table })
                } catch (refused: TableRenames.Refused) {
                    return@access refused.failure
                }
                steps.forEach { (from, to) -> tables[to.lowercase()] = checkNotNull(tables.remove(from.lowercase())).moveTo(to) }
                SculkResult.ok()
            }
        }.flatMap { it }
    }

    private fun checkModelled(stored: FakeTable, schema: EntitySchema<*>) {
        val entity = schema.serializer.descriptor.serialName
        check(stored.entity == entity) {
            "FakeDatabase cannot model $entity and ${stored.entity} sharing table ${schema.table}; test a shared table on a real engine."
        }
        val renamed = schema.columns.any { column -> stored.schema.column(column.name)?.let { it.stored != column.stored } == true }
        check(!renamed) {
            "FakeDatabase cannot model $entity stored under two column namings in table ${schema.table}; test that on a real engine."
        }
    }

    // The fake keeps rows, not SQL, so it cannot run what a block would send.
    override suspend fun <R> connection(block: (Connection) -> R): SculkResult<R> = SculkFailure.UnsupportedCapability(
        "a JDBC connection",
        "FakeDatabase keeps rows in memory and runs no SQL",
        hint = "Test code that uses Database.connection against SQLite through Sqlite.file.",
    )

    override suspend fun migrate(scripts: List<MigrationScript>, history: String): SculkResult<MigrationReport> {
        check(currentCoroutineContext()[key] == null) { "migrate commits each script itself, so it cannot run inside a transaction." }
        MigrationPlan.checkScripts(scripts)
        MigrationPlan.schema(history)
        if (isClosed) return SculkFailure.Closed("Database $name")
        return migrations.withLock {
            val recorded = histories.getOrPut(history.lowercase()) { mutableListOf() }
            MigrationPlan.pending(name, history, scripts, recorded).map { pending ->
                pending.forEach { script ->
                    recorded += HistoryRow(script.version, script.description, script.checksum, name, clock.now().toEpochMilli(), 0, true)
                }
                MigrationReport(pending.map { it.version }, recorded.maxOfOrNull { it.version } ?: 0)
            }
        }
    }

    override suspend fun <R> transaction(options: TransactionOptions, block: suspend () -> R): SculkResult<R> {
        currentCoroutineContext()[key]?.let { return join(it, block) }
        return TransactionRuns.retrying(name, options, { retried.incrementAndGet() }) { deadline -> once(options, deadline, block) }
    }

    private suspend fun <R> once(options: TransactionOptions, deadline: TimeMark?, block: suspend () -> R): SculkResult<R> {
        if (isClosed) return SculkFailure.Closed("Database $name")
        injected("begin a transaction")?.let { return it }
        waiting.incrementAndGet()
        val began = try {
            withinOrNot(TransactionRuns.left(deadline), { transactions.lock() }, { transactions.unlock() })
        } finally {
            waiting.decrementAndGet()
        }
        if (!began) return TransactionRuns.neverBegan(name, options)
        try {
            val transaction = FakeTransaction(key, snapshot(), options.readOnly)
            open.set(transaction)
            try {
                return run(transaction, options, deadline, block)
            } finally {
                open.set(null)
            }
        } finally {
            transactions.unlock()
        }
    }

    /**
     * One connection, as the fake runs one transaction at a time: active while a transaction is open,
     * with [DatabaseStats.waiting] the transactions queued behind it. Only [TransactionOptions.timeout] ends a wait.
     */
    override fun stats(): DatabaseStats {
        val active = if (open.get() != null) 1 else 0
        return DatabaseStats(1, active, if (isClosed) 0 else 1 - active, waiting.get(), exhausted = 0, retries = retried.get())
    }

    private suspend fun <R> run(
        transaction: FakeTransaction,
        options: TransactionOptions,
        deadline: TimeMark?,
        block: suspend () -> R,
    ): SculkResult<R> {
        var committed = false
        try {
            val ran = TransactionRuns.bounded(deadline) { withContext(transaction) { block() } }
                ?: return TransactionRuns.timeout(name, options)
            transaction.failure?.let { return it }
            committed = true
            return SculkResult.success(ran.value)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return blockFailure(error)
        } finally {
            if (!committed) restore(transaction.snapshot)
        }
    }

    private suspend fun <R> join(transaction: FakeTransaction, block: suspend () -> R): SculkResult<R> {
        val value = try {
            block()
        } catch (error: Throwable) {
            val failure = blockFailure(error).also(transaction::fail)
            if (error is CancellationException || error !is Exception) throw error
            return failure
        }
        return transaction.failure ?: SculkResult.success(value)
    }

    internal suspend fun inTransaction(): Boolean = currentCoroutineContext()[key] != null

    /** Returns [failure] of a refused call, and fails the open transaction with it when there is one. */
    internal suspend fun <F : SculkFailure> refuse(failure: F): F {
        currentCoroutineContext()[key]?.fail(failure)
        return failure
    }

    /** Runs [block] as one repository operation, refusing it from outside an open transaction. */
    internal suspend fun <R> access(operation: String, write: Boolean = false, block: () -> R): SculkResult<R> {
        if (isClosed) return refuse(SculkFailure.Closed("Database $name"))
        val inside = currentCoroutineContext()[key]
        injected(operation)?.let { failure -> return failure.also { inside?.fail(it) } }
        if (write && inside?.readOnly == true) {
            val refused = SQLException("cannot $operation in a read-only transaction", READ_ONLY_TRANSACTION)
            return DatabaseFailure.QueryFailed(name, operation, refused).also(inside::fail)
        }
        val active = open.get()
        check(active == null || inside === active) {
            "FakeDatabase cannot model isolation: '$operation' ran outside the transaction that is open. " +
                "Run it inside the transaction, after it, or test the overlap on a real engine."
        }
        return try {
            SculkResult.success(block())
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            failureOf(operation, error).also { failure -> inside?.fail(failure) }
        } catch (error: Error) {
            inside?.fail(SculkFailure.OperationFailed(operation, error))
            throw error
        }
    }

    private fun injected(operation: String): SculkFailure? {
        val fault = faults.take(operation, INJECTABLE) ?: return null
        return fault.failure ?: SculkFailure.Timeout(
            "'$operation' on database $name",
            INJECTED_TIMEOUT,
            hint = "Injected by FakeDatabase.faults, as a statement past DatabaseSettings.queryTimeout fails.",
        )
    }

    // A block that throws is the caller's code failing, not a statement.
    private fun blockFailure(error: Throwable): SculkFailure =
        (error as? SculkFailureException)?.failure ?: SculkFailure.OperationFailed("run a transaction on database $name", error)

    private fun failureOf(operation: String, error: Exception): SculkFailure = when (error) {
        is RowException -> SculkFailure.InvalidInput(error.column, error.expected, error.received, error.hint)
        is SQLException -> DatabaseFailure.ConstraintViolated(name, operation, error)
        else -> DatabaseFailure.QueryFailed(name, operation, error)
    }

    private fun snapshot(): Map<FakeTable, LinkedHashMap<Any, Row>> = tables.values.associateWith { it.copy() }

    private fun restore(snapshot: Map<FakeTable, LinkedHashMap<Any, Row>>) {
        tables.values.forEach { table -> table.replace(snapshot[table] ?: LinkedHashMap()) }
    }

    override fun close() {
        closed.set(true)
    }

    override fun toString(): String = "FakeDatabase($name)"

    private companion object {
        val INJECTABLE = setOf(Faults.Kind.FAIL, Faults.Kind.TIME_OUT)

        // DatabaseSettings's default queryTimeout.
        val INJECTED_TIMEOUT = 1.minutes

        // SQLState read_only_sql_transaction, as PostgreSQL, MySQL and MariaDB report it.
        const val READ_ONLY_TRANSACTION = "25006"
    }
}

/** One table's rows by key, in insertion order, the shape its first repository gave it, and its indexes. */
internal class FakeTable(val entity: String, val schema: EntitySchema<*>) {
    private class Unique(val name: String, val columns: List<Int>)

    private val declared = mutableListOf<SchemaIndex>()

    private var rows = LinkedHashMap<Any, Row>()

    // Indexes are schema, as on an engine: a rolled-back transaction keeps them.
    private val uniques = mutableListOf<Unique>()

    // Set once the table is renamed: its rows went with the new name, and a statement naming the old one fails, as on an engine.
    private var moved = false

    fun <R> read(block: (Map<Any, Row>) -> R): R = synchronized(this) {
        checkPresent()
        block(rows)
    }

    /**
     * Applies [block] to a copy and keeps it only when [block] returns and the copy keeps every unique
     * index, so a failed batch leaves nothing behind.
     */
    fun <R> write(block: (LinkedHashMap<Any, Row>) -> R): R = synchronized(this) {
        checkPresent()
        val copy = LinkedHashMap(rows)
        block(copy).also {
            uniques.forEach { unique -> checkUnique(copy, unique) }
            rows = copy
        }
    }

    private fun checkPresent() {
        check(!moved) { "There is no table ${schema.table}: it was renamed. Open the repository again under the new name." }
    }

    /**
     * This table under the name [to], its rows, indexes and key counter with it, the indexes named after
     * the old table renamed after the new one; this one is then gone.
     */
    fun moveTo(to: String): FakeTable = synchronized(this) {
        checkPresent()
        FakeTable(entity, schema.renamed(to)).also { table ->
            table.rows = rows
            table.lastKey = lastKey
            table.declared += declared.map { it.renamed(schema.table, to) }
            table.uniques += uniques.map { unique ->
                val stored = unique.columns.map { schema.columns[it].stored }
                val name = if (TableRenames.derived(schema.table, unique.name, stored, unique = true)) {
                    SchemaIndex.named(to, stored, unique = true)
                } else {
                    unique.name
                }
                Unique(name, unique.columns)
            }
            moved = true
        }
    }

    /** Adds [indexes] not added yet; throws [SQLException] when rows already repeat in a unique one, adding none. */
    fun index(indexes: List<SchemaIndex>) = synchronized(this) {
        val missing = missing(indexes)
        val added = missing.filter { it.unique }.map { index -> Unique(index.name, index.columns.map { it.index }) }
        added.forEach { unique -> checkUnique(rows, unique) }
        uniques += added
        declared += missing
    }

    fun missing(indexes: List<SchemaIndex>): List<SchemaIndex> = synchronized(this) {
        indexes.filter { index -> declared.none { it.name.equals(index.name, ignoreCase = true) } }
    }

    /** The shape an engine would report for a table [schema] created: no defaults, the key and its declared indexes. */
    fun shape(): TableShape = synchronized(this) {
        val columns = schema.columns.map { column ->
            ColumnShape(column.stored, sqlType(column.type), column.type.name, isNullable = column.nullable, default = null)
        }
        val indexes = declared.map { index -> IndexShape(index.name, index.columns.map { it.stored }, index.unique) }
        TableShape(schema.table, columns, listOf(schema.key.stored), indexes)
    }

    private fun sqlType(type: ColumnType): Int = when (type) {
        ColumnType.BOOLEAN -> Types.BOOLEAN
        ColumnType.INTEGER -> Types.INTEGER
        ColumnType.BIGINT -> Types.BIGINT
        ColumnType.REAL -> Types.REAL
        ColumnType.DOUBLE -> Types.DOUBLE
        ColumnType.TEXT -> Types.VARCHAR
    }

    // A row with null in any indexed column never conflicts, as on every engine.
    private fun checkUnique(rows: Map<Any, Row>, unique: Unique) {
        val seen = HashSet<List<Any?>>()
        rows.values.forEach { row ->
            val values = unique.columns.map { row[it] }
            if (values.none { it == null } && !seen.add(values)) {
                throw SQLIntegrityConstraintViolationException("Duplicate entry $values for key '${unique.name}'.", "23505")
            }
        }
    }

    fun copy(): LinkedHashMap<Any, Row> = synchronized(this) { LinkedHashMap(rows) }

    fun replace(contents: LinkedHashMap<Any, Row>) = synchronized(this) { rows = contents }

    // Counts up past every key ever used and is not rolled back, as engine sequences are not.
    private var lastKey = 0L

    fun nextKey(keys: Collection<Any>): Long = synchronized(this) {
        lastKey = maxOf(lastKey, keys.maxOfOrNull { (it as Number).toLong() } ?: 0L) + 1
        lastKey
    }
}

private class FakeTransactionKey : CoroutineContext.Key<FakeTransaction>

private class FakeTransaction(key: FakeTransactionKey, val snapshot: Map<FakeTable, LinkedHashMap<Any, Row>>, val readOnly: Boolean) :
    AbstractCoroutineContextElement(key) {
    private val firstFailure = AtomicReference<SculkFailure?>()

    val failure: SculkFailure? get() = firstFailure.get()

    fun fail(failure: SculkFailure) {
        firstFailure.compareAndSet(null, failure)
    }
}
