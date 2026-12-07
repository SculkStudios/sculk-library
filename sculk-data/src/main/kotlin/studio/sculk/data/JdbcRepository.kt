package studio.sculk.data

import kotlinx.serialization.KSerializer
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import java.sql.Connection
import java.sql.PreparedStatement

internal class JdbcRepository<T : Any, K : Any>(
    private val database: JdbcDatabase,
    private val schema: EntitySchema<T>,
    private val idSerializer: KSerializer<K>,
    private val statements: Statements,
) : Repository<T, K> {
    override val table: String get() = schema.table

    override suspend fun insert(entity: T): SculkResult<Unit> = write("insert into $table", statements.insert, listOf(entity))

    override suspend fun upsert(entity: T): SculkResult<Unit> = write("upsert into $table", statements.upsert, listOf(entity))

    override suspend fun insertAll(entities: Collection<T>): SculkResult<Unit> = write("insert into $table", statements.insert, entities)

    override suspend fun upsertAll(entities: Collection<T>): SculkResult<Unit> = write("upsert into $table", statements.upsert, entities)

    override suspend fun findById(id: K): SculkResult<T?> {
        val key = encodeValue(idSerializer, id)
        checkKey(key)?.let { return it }
        return database.withConnection("read from $table") { connection ->
            connection.prepareStatement(statements.findById).use { statement ->
                statement.bind(1, schema.key.type, key)
                select(statement).firstOrNull()
            }
        }
    }

    override suspend fun findAll(): SculkResult<List<T>> =
        database.withConnection("read from $table") { connection -> connection.prepareStatement(statements.findAll).use(::select) }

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
            connection.prepareStatement(sql).use { statement ->
                if (encoded != null) statement.bind(1, column.type, encoded)
                select(statement)
            }
        }
    }

    override suspend fun count(): SculkResult<Long> = database.withConnection("count $table") { connection ->
        connection.prepareStatement(statements.count).use { statement ->
            statement.executeQuery().use { result ->
                result.next()
                result.getLong(1)
            }
        }
    }

    override suspend fun deleteById(id: K): SculkResult<Boolean> {
        val key = encodeValue(idSerializer, id)
        checkKey(key)?.let { return it }
        return database.withConnection("delete from $table") { connection ->
            connection.prepareStatement(statements.deleteById).use { statement ->
                statement.bind(1, schema.key.type, key)
                statement.executeUpdate() > 0
            }
        }
    }

    private suspend fun write(operation: String, sql: String, entities: Collection<T>): SculkResult<Unit> {
        if (entities.isEmpty()) return SculkResult.ok()
        val rows = entities.map(schema::encode)
        rows.firstNotNullOfOrNull { checkKey(it[schema.key.index]) }?.let { return it }
        if (rows.size == 1) {
            return database.withConnection(operation) { connection -> execute(connection, sql, rows) }
        }
        return database.atomically(operation) { connection -> execute(connection, sql, rows) }
    }

    private fun execute(connection: Connection, sql: String, rows: List<Row>) {
        connection.prepareStatement(sql).use { statement ->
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
