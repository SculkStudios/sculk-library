package studio.sculk.data

import kotlinx.serialization.KSerializer
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.SQLException
import java.sql.SQLIntegrityConstraintViolationException

internal class JdbcRepository<T : Any, K : Any>(
    private val database: JdbcDatabase,
    private val schema: EntitySchema<T>,
    private val idSerializer: KSerializer<K>,
    private val statements: Statements,
    private val dialect: Dialect,
) : Repository<T, K>,
    TransactionBound {
    private val compiler = QueryCompiler(dialect, schema)

    // Every column in schema order, so a returned row reads as a selected one.
    private val updateReturning = dialect.updateReturning(schema.columns.map { it.stored })

    override val table: String get() = schema.table

    override suspend fun refuseInTransaction(failure: () -> SculkFailure): SculkFailure? =
        if (database.inTransaction()) database.refuse(failure()) else null

    override suspend fun insert(entity: T): SculkResult<Unit> = write("insert into $table", statements.insert, listOf(entity))

    override suspend fun upsert(entity: T): SculkResult<Unit> = write("upsert into $table", statements.upsert, listOf(entity))

    override suspend fun insertIfAbsent(entity: T): SculkResult<Boolean> {
        val row = schema.encode(entity)
        (checkKey(row[schema.key.index]) ?: indexedTextFailure(schema, row))?.let { return database.refuse(it) }
        val skipping = statements.insertIfAbsent
        return database.withConnection("insert into $table", write = true) { connection ->
            if (skipping != null) {
                connection.bounded(skipping).use { statement ->
                    bindRow(statement, row)
                    statement.executeUpdate() > 0
                }
            } else {
                insertUnlessDuplicate(connection, row)
            }
        }
    }

    // PostgreSQL aborts a transaction on any failed statement, so the insert runs behind a savepoint the duplicate rolls back to.
    private fun insertUnlessDuplicate(connection: Connection, row: Row): Boolean {
        val savepoint = if (connection.autoCommit) null else connection.setSavepoint()
        try {
            connection.bounded(statements.insert).use { statement ->
                bindRow(statement, row)
                statement.executeUpdate()
            }
        } catch (error: SQLException) {
            if (!dialect.isDuplicateKey(error)) throw error
            savepoint?.let(connection::rollback)
            return false
        }
        savepoint?.let(connection::releaseSavepoint)
        return true
    }

    override suspend fun insertAll(entities: Collection<T>): SculkResult<Unit> = write("insert into $table", statements.insert, entities)

    override suspend fun upsertAll(entities: Collection<T>): SculkResult<Unit> = write("upsert into $table", statements.upsert, entities)

    override suspend fun findById(id: K): SculkResult<T?> {
        val key = encodeValue(idSerializer, id)
        checkKey(key)?.let { return database.refuse(it) }
        return database.withConnection("read from $table") { connection ->
            connection.bounded(statements.findById).use { statement ->
                statement.bind(1, schema.key.type, key)
                select(statement).firstOrNull()
            }
        }
    }

    override suspend fun findAll(): SculkResult<List<T>> =
        database.withConnection("read from $table") { connection -> connection.bounded(statements.findAll).use(::select) }

    override suspend fun <V> findBy(property: String, value: V, serializer: KSerializer<V>): SculkResult<List<T>> {
        val column = requireNotNull(schema.column(property)) {
            "${schema.serializer.descriptor.serialName} has no property '$property'; it has ${schema.columns.map { it.name }}."
        }
        require(EntitySchema.typeOf(serializer.descriptor) == column.type) {
            "$table.$property is stored as ${column.type}, but ${serializer.descriptor.serialName} is not."
        }
        val encoded = encodeValue(serializer, value)
        val sql = statements.findBy(column, isNull = encoded == null)
        return database.withConnection("read from $table") { connection ->
            connection.bounded(sql).use { statement ->
                if (encoded != null) statement.bind(1, column.type, encoded)
                select(statement)
            }
        }
    }

    override suspend fun count(): SculkResult<Long> = database.withConnection("count $table") { connection ->
        connection.bounded(statements.count).use { statement ->
            statement.executeQuery().use { result ->
                result.next()
                result.getLong(1)
            }
        }
    }

    override suspend fun deleteById(id: K): SculkResult<Boolean> {
        val key = encodeValue(idSerializer, id)
        checkKey(key)?.let { return database.refuse(it) }
        return database.withConnection("delete from $table", write = true) { connection ->
            connection.bounded(statements.deleteById).use { statement ->
                statement.bind(1, schema.key.type, key)
                statement.executeUpdate() > 0
            }
        }
    }

    override suspend fun insertAndGetKey(entity: T): SculkResult<K> {
        check(schema.generatedKey) { "$table.${schema.key.name} is not marked @GeneratedKey, so the engine does not assign it." }
        val row = schema.encode(entity)
        val others = schema.columns.filter { it !== schema.key }
        indexedTextFailure(schema, row)?.let { return database.refuse(it) }
        val returning = dialect.returning(schema.key.stored) != null
        return database.withConnection("insert into $table", write = true) { connection ->
            val statement = if (returning) {
                connection.bounded(statements.insertGenerated)
            } else {
                connection.bounded(statements.insertGenerated, arrayOf(schema.key.stored))
            }
            statement.use {
                others.forEachIndexed { position, column -> statement.bind(position + 1, column.type, row[column.index]) }
                val keys = if (returning) statement.executeQuery() else statement.executeUpdate().let { statement.generatedKeys }
                keys.use { result ->
                    check(result.next()) { "The engine returned no generated key for $table." }
                    val key: Any = if (schema.key.type == ColumnType.INTEGER) result.getInt(1) else result.getLong(1)
                    decodeValue(idSerializer, key)
                }
            }
        }
    }

    override suspend fun forEachPage(where: Condition?, pageSize: Int, action: suspend (List<T>) -> Unit): SculkResult<Long> =
        Paging.pages(schema, where, pageSize, { select(it) }, action)

    override suspend fun select(query: Query): SculkResult<List<T>> {
        check(!query.locking || database.inTransaction()) { LOCK_OUTSIDE_TRANSACTION }
        val sql = compiler.select(query)
        return database.withConnection("read from $table") { connection ->
            connection.bounded(sql.text).use { statement ->
                sql.bind(statement)
                select(statement)
            }
        }
    }

    override suspend fun aggregate(aggregation: Aggregation): SculkResult<List<AggregateRow>> {
        val sql = compiler.aggregate(aggregation)
        return database.withConnection("aggregate $table") { connection ->
            connection.bounded(sql.text).use { statement ->
                sql.bind(statement)
                statement.executeQuery().use { result ->
                    buildList { while (result.next()) add(aggregation.row(aggregation.read(result))) }
                }
            }
        }
    }

    override suspend fun count(where: Condition): SculkResult<Long> {
        val sql = compiler.count(where)
        return database.withConnection("count $table") { connection ->
            connection.bounded(sql.text).use { statement ->
                sql.bind(statement)
                statement.executeQuery().use { result ->
                    result.next()
                    result.getLong(1)
                }
            }
        }
    }

    override suspend fun exists(where: Condition): SculkResult<Boolean> {
        val sql = compiler.exists(where)
        return database.withConnection("read from $table") { connection ->
            connection.bounded(sql.text).use { statement ->
                sql.bind(statement)
                statement.executeQuery().use { it.next() }
            }
        }
    }

    override suspend fun update(where: Condition, vararg assignments: Assignment): SculkResult<Int> {
        val sql = compiler.update(where, assignments.toList())
        indexedAssignmentFailure(schema, assignments.toList())?.let { return database.refuse(it) }
        return change("update $table", sql)
    }

    override suspend fun updateAndGet(where: Condition, vararg assignments: Assignment): SculkResult<List<T>> {
        val changes = assignments.toList()
        val update = compiler.update(where, changes)
        indexedAssignmentFailure(schema, changes)?.let { return database.refuse(it) }
        if (updateReturning == null) {
            val locking = compiler.select(Query.where(where).forUpdate())
            return database.atomically("update $table") { connection -> lockedUpdate(connection, locking, changes) }
        }
        return database.withConnection("update $table", write = true) { connection ->
            connection.bounded("${update.text} $updateReturning").use { statement ->
                update.bind(statement)
                select(statement)
            }
        }
    }

    // The rows stay locked until the transaction ends, so they still match [locking] when updated by key, and a
    // row that starts matching meanwhile is neither changed nor returned.
    private fun lockedUpdate(connection: Connection, locking: Sql, changes: List<Assignment>): List<T> {
        val keys = connection.bounded(locking.text).use { statement ->
            locking.bind(statement)
            statement.executeQuery().use { result ->
                buildList { while (result.next()) add(checkNotNull(result.row(schema)[schema.key.index])) }
            }
        }
        return keys.chunked(BATCH).flatMap { chunk ->
            val update = compiler.update(compiler.byKeys(chunk), changes)
            connection.bounded(update.text).use { statement ->
                update.bind(statement)
                statement.executeUpdate()
            }
            val read = compiler.select(Query.where(compiler.byKeys(chunk)).forUpdate())
            connection.bounded(read.text).use { statement ->
                read.bind(statement)
                select(statement)
            }
        }
    }

    override suspend fun delete(where: Condition): SculkResult<Int> = change("delete from $table", compiler.delete(where))

    private suspend fun change(operation: String, sql: Sql): SculkResult<Int> =
        database.withConnection(operation, write = true) { connection ->
            connection.bounded(sql.text).use { statement ->
                sql.bind(statement)
                statement.executeUpdate()
            }
        }

    private suspend fun write(operation: String, sql: String, entities: Collection<T>): SculkResult<Unit> {
        if (entities.isEmpty()) return SculkResult.ok()
        val rows = entities.map(schema::encode)
        rows.firstNotNullOfOrNull { checkKey(it[schema.key.index]) ?: indexedTextFailure(schema, it) }?.let { return database.refuse(it) }
        if (rows.size == 1) {
            return database.withConnection(operation, write = true) { connection -> execute(connection, sql, rows) }
        }
        return database.atomically(operation) { connection -> execute(connection, sql, rows) }
    }

    private fun execute(connection: Connection, sql: String, rows: List<Row>) {
        try {
            executeAll(connection, sql, rows)
        } catch (error: SQLException) {
            if (sql != statements.upsert || !DriverSupport.isUpsertCollision(error)) throw error
            val reason = "Another row of $table already holds a value of one of its unique indexes."
            throw SQLIntegrityConstraintViolationException(reason, "23000", error.errorCode, error)
        }
    }

    private fun executeAll(connection: Connection, sql: String, rows: List<Row>) {
        connection.bounded(sql).use { statement ->
            if (rows.size == 1) {
                bindRow(statement, rows.single())
                statement.executeUpdate()
                return
            }
            rows.chunked(BATCH).forEach { chunk ->
                chunk.forEach { row ->
                    bindRow(statement, row)
                    statement.addBatch()
                }
                statement.executeBatch()
            }
        }
    }

    // A statement the network or a lock never answers would hold its connection and thread for good.
    private fun Connection.bounded(sql: String, keys: Array<String>? = null): PreparedStatement {
        val statement = if (keys == null) prepareStatement(sql) else prepareStatement(sql, keys)
        try {
            statement.queryTimeout = database.queryTimeoutSeconds
        } catch (error: SQLException) {
            statement.close()
            throw error
        }
        return statement
    }

    private fun bindRow(statement: PreparedStatement, row: Row) {
        schema.columns.forEach { column -> statement.bind(column.index + 1, column.type, row[column.index]) }
    }

    private fun select(statement: PreparedStatement): List<T> = statement.executeQuery().use { result ->
        buildList { while (result.next()) add(schema.decode(result.row(schema))) }
    }

    private fun checkKey(key: Any?): SculkFailure? = textKeyFailure(schema, key)

    override fun toString(): String = "Repository($table)"

    private companion object {
        // Bounds the parameters a driver buffers per round trip; one batch still commits as a whole.
        const val BATCH = 500
    }
}

internal const val LOCK_OUTSIDE_TRANSACTION =
    "forUpdate locks rows until the transaction ends, so it needs Database.transaction; outside one it would protect nothing."

/** A text key no engine can be trusted to store, or null when [key] is fine. */
internal fun textKeyFailure(schema: EntitySchema<*>, key: Any?): SculkFailure? {
    if (key !is String) return null
    val length = key.codePointCount(0, key.length)
    if (length <= EntitySchema.MAX_TEXT_KEY) return null
    return SculkFailure.InvalidInput(
        "${schema.table}.${schema.key.name}",
        "a key of at most ${EntitySchema.MAX_TEXT_KEY} characters",
        "$length characters",
        "MySQL and MariaDB index text keys as VARCHAR(255), so every engine holds keys to that length.",
    )
}
