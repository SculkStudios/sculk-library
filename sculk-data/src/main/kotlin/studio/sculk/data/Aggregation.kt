package studio.sculk.data

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.map
import java.sql.ResultSet

internal enum class AggregateFunction {
    COUNT,
    COUNT_DISTINCT,
    MIN,
    MAX,
    SUM,
}

/**
 * A value [Repository.aggregate] computes over each group of rows: [Aggregate.count], [Field.countDistinct], [Field.max],
 * [Field.min] or [sum]. An [AggregateRow] is read with the very aggregate its [Aggregation] was built
 * with; two calls of [Field.max] are two aggregates.
 */
@SculkExperimental
public class Aggregate<V> internal constructor(
    internal val function: AggregateFunction,
    internal val field: Field<*>?,
    internal val result: ColumnType = field?.type ?: ColumnType.BIGINT,
) {
    init {
        require(function == AggregateFunction.COUNT || field != null) { "Only a row count takes no field." }
        require(field?.type != ColumnType.BOOLEAN || function == AggregateFunction.COUNT || function == AggregateFunction.COUNT_DISTINCT) {
            "${field?.property} is a boolean, which PostgreSQL neither orders nor sums; count the rows where it is true instead."
        }
    }

    /** Sorts an [Aggregation]'s groups by this value, smallest first and nulls before every value. */
    public fun ascending(): Order = Order(toString(), result, descending = false, aggregate = this)

    /** Sorts an [Aggregation]'s groups by this value, largest first and nulls after every value. */
    public fun descending(): Order = Order(toString(), result, descending = true, aggregate = this)

    /** [stored], this aggregate's value in storage form, as a [V]. */
    @Suppress("UNCHECKED_CAST")
    internal fun decode(stored: Any?): V = when (function) {
        AggregateFunction.MIN, AggregateFunction.MAX -> checkNotNull(field).decode(stored) as V
        AggregateFunction.COUNT, AggregateFunction.COUNT_DISTINCT, AggregateFunction.SUM -> stored as V
    }

    override fun toString(): String = "${function.name.lowercase()}(${field?.property ?: "*"})"

    @SculkExperimental
    public companion object {
        /** How many rows each group has. */
        public fun count(): Aggregate<Long> = Aggregate(AggregateFunction.COUNT, null)
    }
}

/** The total of an `Int` property over each group, as a `Long`; zero for a group whose values are all null. */
@SculkExperimental
@JvmName("sumOfInt")
public fun Field<out Int?>.sum(): Aggregate<Long> = Aggregate(AggregateFunction.SUM, this, ColumnType.BIGINT)

/** The total of a `Long` property over each group; zero for a group whose values are all null. Overflow fails the statement. */
@SculkExperimental
public fun Field<out Long?>.sum(): Aggregate<Long> = Aggregate(AggregateFunction.SUM, this, ColumnType.BIGINT)

/** The total of a `Float` property over each group, as a `Double`; zero for a group whose values are all null. */
@SculkExperimental
@JvmName("sumOfFloat")
public fun Field<out Float?>.sum(): Aggregate<Double> = Aggregate(AggregateFunction.SUM, this, ColumnType.DOUBLE)

/** The total of a `Double` property over each group; zero for a group whose values are all null. */
@SculkExperimental
@JvmName("sumOfDouble")
public fun Field<out Double?>.sum(): Aggregate<Double> = Aggregate(AggregateFunction.SUM, this, ColumnType.DOUBLE)

/**
 * What [Repository.aggregate] computes: [values] over the rows matching [where], one result per group
 * of rows sharing the [groupBy] properties. Immutable: each function returns a new aggregation. Groups
 * come in no particular order unless [orderBy] sorts them, by a grouped property or a computed value:
 *
 * ```
 * val votes = Aggregate.count()
 * val last = receivedAt.max()
 * events.aggregate(Aggregation.of(votes, last).where(receivedAt ge since).groupBy(player).orderBy(votes.descending()).limit(10))
 * ```
 */
@SculkExperimental
public class Aggregation private constructor(
    internal val values: List<Aggregate<*>>,
    internal val where: Condition?,
    internal val groups: List<Field<*>>,
    internal val orders: List<Order>,
    internal val limit: Int?,
    internal val offset: Long,
) {
    /** This aggregation over the rows that also match [condition]. */
    public fun where(condition: Condition): Aggregation =
        Aggregation(values, where?.let { it and condition } ?: condition, groups, orders, limit, offset)

    /**
     * This aggregation grouping rows by [fields] after the properties it already groups by, so each
     * result is one set of their values. Rows where a grouped property is null group together. Throws
     * [IllegalArgumentException] for a property grouped twice.
     */
    public fun groupBy(vararg fields: Field<*>): Aggregation {
        val grouped = groups + fields
        require(grouped.map { it.property }.distinct().size == grouped.size) {
            "An aggregation groups by each property once, not ${grouped.map { it.property }}."
        }
        return Aggregation(values, where, grouped, orders, limit, offset)
    }

    /** This aggregation sorted by [orders] after any keys it already had; each sorts by a grouped property or one of its values. */
    public fun orderBy(vararg orders: Order): Aggregation = Aggregation(values, where, groups, this.orders + orders, limit, offset)

    /** This aggregation returning at most [count] groups. Throws [IllegalArgumentException] for a negative [count]. */
    public fun limit(count: Int): Aggregation {
        require(count >= 0) { "A limit is at least 0, but was $count." }
        return Aggregation(values, where, groups, orders, count, offset)
    }

    /** This aggregation skipping its first [count] groups. Throws [IllegalArgumentException] for a negative [count]. */
    public fun offset(count: Long): Aggregation {
        require(count >= 0) { "An offset is at least 0, but was $count." }
        return Aggregation(values, where, groups, orders, limit, count)
    }

    /** One stored result, the grouped values then the computed ones, in storage form, as a row. */
    internal fun row(stored: List<Any?>): AggregateRow {
        val keys = groups.mapIndexed { position, field -> field.property to field.decode(stored[position]) }.toMap()
        val computed = values.mapIndexed { position, value -> value to value.decode(stored[groups.size + position]) }.toMap()
        return AggregateRow(keys, computed)
    }

    /** The current row of a result selected as the grouped properties then the values, in storage form. */
    internal fun read(result: ResultSet): List<Any?> {
        val keys = groups.mapIndexed { position, field -> result.value(position + 1, field.type) }
        return keys + values.mapIndexed { position, value -> result.value(groups.size + position + 1, value.result) }
    }

    override fun toString(): String =
        "Aggregation(values=$values, where=$where, groupBy=${groups.map { it.property }}, orderBy=$orders, limit=$limit, offset=$offset)"

    @SculkExperimental
    public companion object {
        /** [values] over every row, as one group until [groupBy] splits it. Throws [IllegalArgumentException] for none, or one twice. */
        public fun of(vararg values: Aggregate<*>): Aggregation {
            require(values.isNotEmpty()) { "An aggregation computes at least one value." }
            require(values.distinct().size == values.size) { "An aggregation computes each aggregate once." }
            return Aggregation(values.toList(), null, emptyList(), emptyList(), null, 0)
        }
    }
}

/** One group [Repository.aggregate] returned: the values of its grouped properties and of each aggregate. */
@SculkExperimental
public class AggregateRow internal constructor(private val keys: Map<String, Any?>, private val values: Map<Aggregate<*>, Any?>) {
    /** This group's value of [field]. Throws [IllegalArgumentException] when the aggregation does not group by it. */
    @Suppress("UNCHECKED_CAST")
    public operator fun <V> get(field: Field<V>): V {
        require(field.property in keys) { "The aggregation does not group by ${field.property}; it groups by ${keys.keys}." }
        return keys[field.property] as V
    }

    /** This group's value of [aggregate]. Throws [IllegalArgumentException] when the aggregation does not compute it. */
    @Suppress("UNCHECKED_CAST")
    public operator fun <V> get(aggregate: Aggregate<V>): V {
        require(aggregate in values) { "The aggregation does not compute $aggregate; it computes ${values.keys}." }
        return values[aggregate] as V
    }

    override fun toString(): String = "AggregateRow(${(keys.entries + values.entries).joinToString { "${it.key}=${it.value}" }})"
}

/**
 * [value] over the rows matching [where], or every row when it is null: one group, so a count or a sum
 * of no rows is zero and a [Field.max] or [Field.min] of none is null.
 */
@SculkExperimental
public suspend fun <V> Repository<*, *>.aggregate(value: Aggregate<V>, where: Condition? = null): SculkResult<V> {
    val aggregation = Aggregation.of(value).let { all -> where?.let(all::where) ?: all }
    return aggregate(aggregation).map { rows -> rows.single()[value] }
}
