package studio.sculk.data.testing

import kotlinx.serialization.KSerializer
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.data.AggregateRow
import studio.sculk.data.Aggregation
import studio.sculk.data.Assignment
import studio.sculk.data.Change
import studio.sculk.data.ColumnType
import studio.sculk.data.Condition
import studio.sculk.data.EntitySchema
import studio.sculk.data.LOCK_OUTSIDE_TRANSACTION
import studio.sculk.data.Paging
import studio.sculk.data.Query
import studio.sculk.data.QueryRules
import studio.sculk.data.Repository
import studio.sculk.data.Row
import studio.sculk.data.TransactionBound
import studio.sculk.data.decode
import studio.sculk.data.decodeValue
import studio.sculk.data.encode
import studio.sculk.data.encodeValue
import studio.sculk.data.indexedAssignmentFailure
import studio.sculk.data.indexedTextFailure
import studio.sculk.data.textKeyFailure
import java.sql.SQLIntegrityConstraintViolationException

/** A [Repository] of a [FakeDatabase]: rows are stored encoded, so they read back as a real engine returns them. */
internal class FakeRepository<T : Any, K : Any>(
    private val database: FakeDatabase,
    private val schema: EntitySchema<T>,
    private val idSerializer: KSerializer<K>,
    private val rows: FakeTable,
) : Repository<T, K>,
    TransactionBound {
    private val evaluator = FakeQuery(schema)

    override val table: String get() = schema.table

    override suspend fun refuseInTransaction(failure: () -> SculkFailure): SculkFailure? =
        if (database.inTransaction()) database.refuse(failure()) else null

    override suspend fun insert(entity: T): SculkResult<Unit> = insertAll(listOf(entity))

    override suspend fun upsert(entity: T): SculkResult<Unit> = upsertAll(listOf(entity))

    override suspend fun insertAll(entities: Collection<T>): SculkResult<Unit> = write("insert into $table", entities) { stored, key, row ->
        if (key in stored) throw SQLIntegrityConstraintViolationException("Duplicate key '$key' in $table.", "23505")
        stored[key] = row
    }

    override suspend fun upsertAll(entities: Collection<T>): SculkResult<Unit> = write("upsert into $table", entities) { stored, key, row ->
        stored[key] = row
    }

    // A repeated unique index throws from the write, which then keeps nothing, as ON CONFLICT DO NOTHING skips the row.
    override suspend fun insertIfAbsent(entity: T): SculkResult<Boolean> {
        val row = schema.encode(entity)
        (textKeyFailure(schema, row[schema.key.index]) ?: indexedTextFailure(schema, row))?.let { return database.refuse(it) }
        val key = keyOf(row[schema.key.index])
        return database.access("insert into $table", write = true) {
            try {
                rows.write { stored -> stored.putIfAbsent(key, row) == null }
            } catch (repeated: SQLIntegrityConstraintViolationException) {
                false
            }
        }
    }

    override suspend fun aggregate(aggregation: Aggregation): SculkResult<List<AggregateRow>> {
        QueryRules.check(schema, aggregation)
        return database.access("read from $table") { rows.read { evaluator.aggregate(it.values, aggregation) }.map(aggregation::row) }
    }

    override suspend fun findById(id: K): SculkResult<T?> {
        val key = keyOf(encodeValue(idSerializer, id))
        textKeyFailure(schema, key)?.let { return database.refuse(it) }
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
        textKeyFailure(schema, key)?.let { return database.refuse(it) }
        return database.access("delete from $table", write = true) { rows.write { it.remove(key) != null } }
    }

    override suspend fun insertAndGetKey(entity: T): SculkResult<K> {
        check(schema.generatedKey) { "$table.${schema.key.name} is not marked @GeneratedKey, so the engine does not assign it." }
        val encoded = schema.encode(entity)
        indexedTextFailure(schema, encoded)?.let { return database.refuse(it) }
        return database.access("insert into $table", write = true) {
            rows.write { stored ->
                val next = rows.nextKey(stored.keys)
                val key: Any = if (schema.key.type == ColumnType.INTEGER) Math.toIntExact(next) else next
                stored[key] = encoded.toMutableList().also { it[schema.key.index] = key }
                decodeValue(idSerializer, key)
            }
        }
    }

    override suspend fun forEachPage(where: Condition?, pageSize: Int, action: suspend (List<T>) -> Unit): SculkResult<Long> =
        Paging.pages(schema, where, pageSize, { select(it) }, action)

    override suspend fun select(query: Query): SculkResult<List<T>> {
        check(!query.locking || database.inTransaction()) { LOCK_OUTSIDE_TRANSACTION }
        QueryRules.check(schema, query)
        return database.access("read from $table") { rows.read { query(it.values, query) }.map(schema::decode) }
    }

    override suspend fun count(where: Condition): SculkResult<Long> {
        QueryRules.check(schema, where)
        return database.access("count $table") { rows.read { stored -> stored.values.count { evaluator.matches(it, where) }.toLong() } }
    }

    override suspend fun exists(where: Condition): SculkResult<Boolean> {
        QueryRules.check(schema, where)
        return database.access("read from $table") { rows.read { stored -> stored.values.any { evaluator.matches(it, where) } } }
    }

    override suspend fun update(where: Condition, vararg assignments: Assignment): SculkResult<Int> =
        change(where, assignments.toList()) { it.size }

    override suspend fun updateAndGet(where: Condition, vararg assignments: Assignment): SculkResult<List<T>> =
        change(where, assignments.toList()) { it.map(schema::decode) }

    // One write holds the table, so the rows [result] receives are exactly the ones this change produced.
    private suspend fun <R> change(where: Condition, assignments: List<Assignment>, result: (List<Row>) -> R): SculkResult<R> {
        QueryRules.check(schema, where)
        val columns = QueryRules.check(schema, assignments)
        indexedAssignmentFailure(schema, assignments)?.let { return database.refuse(it) }
        return database.access("update $table", write = true) {
            val changed = rows.write { stored ->
                stored.filterValues { evaluator.matches(it, where) }.map { (key, row) ->
                    val updated = row.toMutableList().also { updated ->
                        columns.zip(assignments).forEach { (column, assignment) ->
                            updated[column.index] = apply(row, column.index, assignment)
                        }
                    }
                    stored[key] = updated
                    updated
                }
            }
            result(changed)
        }
    }

    override suspend fun delete(where: Condition): SculkResult<Int> {
        QueryRules.check(schema, where)
        return database.access("delete from $table", write = true) {
            rows.write { stored ->
                val matched = stored.filterValues { evaluator.matches(it, where) }.keys
                matched.forEach(stored::remove)
                matched.size
            }
        }
    }

    // Every condition and value reads [row] as it was before the update, as SQL does. Overflow throws, as MySQL,
    // MariaDB and PostgreSQL fail the statement; a null column counts as zero, as COALESCE makes it on the engines.
    private fun apply(row: Row, index: Int, assignment: Assignment): Any? {
        assignment.branches?.let { branches ->
            return apply(row, index, if (evaluator.matches(row, branches.condition)) branches.then else branches.otherwise)
        }
        val delta = assignment.value
        val add = assignment.change == Change.ADD
        val current = row[index] ?: zero(delta)
        return when {
            assignment.change == Change.SET -> delta
            current is Int -> if (add) Math.addExact(current, delta as Int) else Math.subtractExact(current, delta as Int)
            current is Long -> if (add) Math.addExact(current, delta as Long) else Math.subtractExact(current, delta as Long)
            current is Float -> if (add) current + delta as Float else current - delta as Float
            current is Double -> if (add) current + delta as Double else current - delta as Double
            else -> throw IllegalStateException("FakeDatabase cannot add to a ${current?.let { it::class.simpleName }}.")
        }
    }

    private fun zero(delta: Any?): Any? = when (delta) {
        is Int -> 0
        is Long -> 0L
        is Float -> 0f
        is Double -> 0.0
        else -> null
    }

    private fun query(rows: Collection<Row>, query: Query): List<Row> = evaluator.select(rows, query)

    private suspend fun write(
        operation: String,
        entities: Collection<T>,
        put: (LinkedHashMap<Any, Row>, Any, Row) -> Unit,
    ): SculkResult<Unit> {
        val encoded = entities.map(schema::encode)
        encoded.firstNotNullOfOrNull { textKeyFailure(schema, it[schema.key.index]) ?: indexedTextFailure(schema, it) }
            ?.let { return database.refuse(it) }
        return database.access(operation, write = true) {
            rows.write { stored -> encoded.forEach { row -> put(stored, keyOf(row[schema.key.index]), row) } }
        }
    }

    // The key column is NOT NULL, so an encoded key is never null.
    private fun keyOf(value: Any?): Any = requireNotNull(value) { "$table.${schema.key.name} encoded to null." }

    override fun toString(): String = "FakeRepository($table)"
}
