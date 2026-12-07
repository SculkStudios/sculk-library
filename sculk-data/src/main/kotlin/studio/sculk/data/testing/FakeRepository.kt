package studio.sculk.data.testing

import kotlinx.serialization.KSerializer
import studio.sculk.SculkResult
import studio.sculk.data.EntitySchema
import studio.sculk.data.Repository
import studio.sculk.data.Row
import studio.sculk.data.decode
import studio.sculk.data.encode
import studio.sculk.data.encodeValue
import studio.sculk.data.textKeyFailure
import java.sql.SQLIntegrityConstraintViolationException

/** A [Repository] of a [FakeDatabase]: rows are stored encoded, so they read back as a real engine returns them. */
internal class FakeRepository<T : Any, K : Any>(
    private val database: FakeDatabase,
    private val schema: EntitySchema<T>,
    private val idSerializer: KSerializer<K>,
    private val rows: FakeTable,
) : Repository<T, K> {
    override val table: String get() = schema.table

    override suspend fun insert(entity: T): SculkResult<Unit> = insertAll(listOf(entity))

    override suspend fun upsert(entity: T): SculkResult<Unit> = upsertAll(listOf(entity))

    override suspend fun insertAll(entities: Collection<T>): SculkResult<Unit> = write("insert into $table", entities) { stored, key, row ->
        if (key in stored) throw SQLIntegrityConstraintViolationException("Duplicate key '$key' in $table.", "23505")
        stored[key] = row
    }

    override suspend fun upsertAll(entities: Collection<T>): SculkResult<Unit> = write("upsert into $table", entities) { stored, key, row ->
        stored[key] = row
    }

    override suspend fun findById(id: K): SculkResult<T?> {
        val key = keyOf(encodeValue(idSerializer, id))
        textKeyFailure(schema, key)?.let { return it }
        return database.access("read from $table") { rows.read { it[key] }?.let(schema::decode) }
    }

    override suspend fun findAll(): SculkResult<List<T>> = database.access("read from $table") {
        rows.read { it.values.toList() }.map(schema::decode)
    }

    override suspend fun <V> findBy(property: String, value: V, serializer: KSerializer<V>): SculkResult<List<T>> {
        val column = requireNotNull(schema.column(property)) {
            "${schema.serializer.descriptor.serialName} has no property '$property'; it has ${schema.columns.map { it.name }}."
        }
        require(EntitySchema.typeOf(serializer.descriptor) == column.type) {
            "$table.$property is stored as ${column.type}, but ${serializer.descriptor.serialName} is not."
        }
        val wanted = encodeValue(serializer, value)
        return database.access("read from $table") {
            rows.read { stored -> stored.values.filter { it[column.index] == wanted } }.map(schema::decode)
        }
    }

    override suspend fun count(): SculkResult<Long> = database.access("count $table") { rows.read { it.size.toLong() } }

    override suspend fun deleteById(id: K): SculkResult<Boolean> {
        val key = keyOf(encodeValue(idSerializer, id))
        textKeyFailure(schema, key)?.let { return it }
        return database.access("delete from $table") { rows.write { it.remove(key) != null } }
    }

    private suspend fun write(
        operation: String,
        entities: Collection<T>,
        put: (LinkedHashMap<Any, Row>, Any, Row) -> Unit,
    ): SculkResult<Unit> {
        val encoded = entities.map(schema::encode)
        encoded.firstNotNullOfOrNull { textKeyFailure(schema, it[schema.key.index]) }?.let { return it }
        return database.access(operation) {
            rows.write { stored -> encoded.forEach { row -> put(stored, keyOf(row[schema.key.index]), row) } }
        }
    }

    // The key column is NOT NULL, so an encoded key is never null.
    private fun keyOf(value: Any?): Any = requireNotNull(value) { "$table.${schema.key.name} encoded to null." }

    override fun toString(): String = "FakeRepository($table)"
}
