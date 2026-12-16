package studio.sculk.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import kotlin.reflect.KProperty1

/**
 * Rows of one table as values of [T], keyed by [K]. Every value is bound as a statement parameter;
 * nothing a caller passes becomes SQL text.
 *
 * Text columns Sculk creates distinguish case and trailing spaces and sort by code point. On an
 * existing table, text equality, grouping and [Field.countDistinct] follow each column's collation.
 * On MySQL and MariaDB that collation also governs ordering and pattern matching.
 *
 * Every function suspends from any context and resumes in the caller's (see [Database]). Inside
 * [Database.transaction] it joins the transaction; outside it commits on its own, and a batch
 * commits all of its rows or none. A write outside a transaction that has started runs to the end
 * and returns its outcome even when the caller is cancelled meanwhile, so a committed change is never
 * reported as a cancellation. Failures are [DatabaseFailure]s, or
 * [studio.sculk.SculkFailure.InvalidInput] for a row the entity cannot be read from or a text key
 * longer than 255 characters.
 */
@SculkExperimental
public interface Repository<T : Any, K : Any> {
    /** The table, as passed to [Database.repository]. */
    public val table: String

    /** Adds [entity]. Fails with [DatabaseFailure.ConstraintViolated] when its key is taken. */
    public suspend fun insert(entity: T): SculkResult<Unit>

    /**
     * Adds [entity] unless a row already holds its key, or its values of a unique [TableIndex]; true
     * when it was added, false when it was not and nothing changed. However many callers race to add
     * one key, exactly one gets true, and a false is not a failure: inside [Database.transaction] the
     * transaction carries on and commits.
     *
     * SQLite and PostgreSQL run it as one `INSERT ... ON CONFLICT DO NOTHING`. MySQL and MariaDB run a
     * plain insert and read their duplicate-key error as false; any other error, such as a broken check
     * a migration added, is still a failure on every engine.
     */
    public suspend fun insertIfAbsent(entity: T): SculkResult<Boolean>

    /**
     * Adds [entity], or replaces every column of the row with its key. Writing back an entity read
     * earlier undoes every change made to the row since; change single columns with [update].
     */
    public suspend fun upsert(entity: T): SculkResult<Unit>

    /** [insert] for every entity in one batch: all are added, or none. */
    public suspend fun insertAll(entities: Collection<T>): SculkResult<Unit>

    /** [upsert] for every entity in one batch: all are written, or none. */
    public suspend fun upsertAll(entities: Collection<T>): SculkResult<Unit>

    /** The row with key [id], or null when there is none. */
    public suspend fun findById(id: K): SculkResult<T?>

    /** Every row, in no particular order. */
    public suspend fun findAll(): SculkResult<List<T>>

    /**
     * Every row whose [property] equals [value], in no particular order; a null [value] matches rows
     * where it is null. Text equality follows the column's collation.
     *
     * Throws [IllegalArgumentException] when the entity has no [property] or [serializer] does not
     * store as that property's [ColumnType].
     */
    public suspend fun <V> findBy(property: String, value: V, serializer: KSerializer<V>): SculkResult<List<T>>

    /** How many rows there are. */
    public suspend fun count(): SculkResult<Long>

    /** Removes the row with key [id]; true when there was one. */
    public suspend fun deleteById(id: K): SculkResult<Boolean>

    /**
     * Adds [entity] without its key, which the engine assigns, and returns that key. [entity]'s own
     * key is ignored. Throws [IllegalStateException] when the key is not marked [GeneratedKey].
     */
    public suspend fun insertAndGetKey(entity: T): SculkResult<K>

    /**
     * The rows [query] selects, in its order. Throws [IllegalArgumentException] when it names a
     * property the entity does not have, or compares one with a value of another storage type.
     */
    public suspend fun select(query: Query): SculkResult<List<T>>

    /** The rows matching [where], in no particular order; [select] with [Query.where]. */
    public suspend fun select(where: Condition): SculkResult<List<T>> = select(Query.where(where))

    /**
     * One row per group [aggregation] makes of the rows it matches, holding the group's grouped values
     * and each aggregate, in its order; without [Aggregation.groupBy], exactly one row over all of them,
     * where a count or sum of no rows is zero and a min or max is null. Grouping and distinct counts
     * use the same text equality as [findBy]. Min and max use the repository's text order.
     * One statement, so the values are consistent with each other.
     *
     * Throws [IllegalArgumentException] when [aggregation] names a property the entity does not have,
     * compares one with a value of another storage type, or sorts by what it neither groups by nor
     * computes.
     */
    public suspend fun aggregate(aggregation: Aggregation): SculkResult<List<AggregateRow>>

    /** How many rows match [where]. Throws as [select] does. */
    public suspend fun count(where: Condition): SculkResult<Long>

    /** Whether any row matches [where]. Throws as [select] does. */
    public suspend fun exists(where: Condition): SculkResult<Boolean>

    /**
     * Sets [assignments] on every row matching [where] and returns how many rows matched, changed or
     * not. The condition and the change are one statement, so a guard in [where] holds when the row
     * changes: `update((id eq player) and (balance ge price), balance minus price)` returns 0 when the
     * balance no longer covers the price, however many spends race (see [Database.transaction]).
     * Columns not assigned are left as they are. Throws as [select] does, and for no assignments, a
     * property set twice, the key, or null for a property that is not nullable.
     */
    public suspend fun update(where: Condition, vararg assignments: Assignment): SculkResult<Int>

    /**
     * [update], returning every row it matched as it is after the change, in no particular order; an
     * empty list when none matched. The change and the read are one atomic step, so the values are the
     * ones this call produced: `updateAndGet(id eq player, votes plus 1)` gives each of any number of
     * concurrent votes its own count, which a [findById] after [update] does not, as another write may
     * land between the two.
     *
     * SQLite and PostgreSQL run it as one `UPDATE ... RETURNING`. MySQL and MariaDB, whose update
     * returns no rows, lock the matching rows with `SELECT ... FOR UPDATE`, update them by key and read
     * them back, in the open transaction or in one of their own; a concurrent write to those rows waits
     * for it. Throws as [update] does.
     */
    public suspend fun updateAndGet(where: Condition, vararg assignments: Assignment): SculkResult<List<T>>

    /** Removes every row matching [where] and returns how many there were. Throws as [select] does. */
    public suspend fun delete(where: Condition): SculkResult<Int>

    /**
     * Hands every row matching [where], or every row when it is null, to [action], [pageSize] rows at a
     * time in key order, and returns how many rows it handed over. Use it for tables too large to read
     * with one [select].
     *
     * Each page is a query of its own for the rows after the last key of the page before (keyset
     * paging): no connection or lock is held between pages, [action] may suspend and use the database,
     * and a page late in the table costs what the first does. Each page reads the table as it stands
     * then, so a row added or rekeyed behind the position is not seen and one ahead of it is. Inside
     * [Database.transaction] every page reads within the transaction.
     *
     * A failed page ends the walk and is returned; what [action] throws reaches the caller. Throws
     * [IllegalArgumentException] for a [pageSize] outside 1 to 10 000, and as [select] does.
     */
    public suspend fun forEachPage(where: Condition? = null, pageSize: Int = 500, action: suspend (List<T>) -> Unit): SculkResult<Long>
}

/** [Repository.findBy] with the serializer of [V]. */
@SculkExperimental
public suspend inline fun <T : Any, K : Any, reified V> Repository<T, K>.findBy(property: String, value: V): SculkResult<List<T>> =
    findBy(property, value, serializer<V>())

/**
 * [Repository.findBy] for [property] of the entity itself, so the value must have the property's
 * type. Named as [field] names it: a property renamed with `@SerialName` needs the string overload.
 */
@SculkExperimental
public suspend inline fun <T : Any, K : Any, reified V> Repository<T, K>.findBy(
    property: KProperty1<T, V>,
    value: V,
): SculkResult<List<T>> = findBy(property.name, value, serializer<V>())
