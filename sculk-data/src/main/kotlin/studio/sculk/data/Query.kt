package studio.sculk.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import studio.sculk.annotation.SculkExperimental

/**
 * A property of an entity, named as its column, whose values [serializer] stores. Conditions,
 * orders and assignments built from it carry their values already encoded, and a repository checks
 * the property exists with that storage type before anything is sent.
 *
 * Throws [IllegalArgumentException] when [serializer] does not store as one column, such as a list.
 */
@SculkExperimental
public class Field<V>(public val property: String, private val serializer: KSerializer<V>) {
    internal val type: ColumnType = requireNotNull(EntitySchema.typeOf(serializer.descriptor)) {
        "$property is a ${serializer.descriptor.serialName}; a field is a boolean, number, character, string or enum, " +
            "or a value class over one."
    }

    private fun encode(value: V): Any? = encodeValue(serializer, value)

    /** Rows where the property equals [value]; a null [value] matches rows where it is null. */
    public infix fun eq(value: V): Condition {
        val encoded = encode(value)
        if (encoded == null) return Condition.IsNull(property, type, negated = false)
        return Condition.Compare(property, type, Comparison.EQ, encoded)
    }

    /**
     * Rows where the property differs from [value], including rows where it is null; a null [value]
     * matches rows where it is not null.
     */
    public infix fun ne(value: V): Condition {
        val encoded = encode(value)
        if (encoded == null) return Condition.IsNull(property, type, negated = true)
        return Condition.Compare(property, type, Comparison.NE, encoded)
    }

    /** Rows where the property is below [value]. Text and enum names compare by code point, `false` before `true`. */
    public infix fun lt(value: V): Condition = ordered(Comparison.LT, value)

    /** Rows where the property is at most [value]. */
    public infix fun le(value: V): Condition = ordered(Comparison.LE, value)

    /** Rows where the property is above [value]. */
    public infix fun gt(value: V): Condition = ordered(Comparison.GT, value)

    /** Rows where the property is at least [value]. */
    public infix fun ge(value: V): Condition = ordered(Comparison.GE, value)

    /**
     * Rows where the property equals one of [values]; none match an empty collection. Throws
     * [IllegalArgumentException] for a null among [values] (use [isNull]) or more than 1000 values,
     * past which engines limit parameters.
     */
    public infix fun isIn(values: Collection<V>): Condition {
        require(values.size <= MAX_IN) { "isIn takes at most $MAX_IN values, but got ${values.size}; split the query." }
        val encoded = values.map { value -> requireNotNull(encode(value)) { "isIn cannot match null; combine it with isNull()." } }
        return Condition.In(property, type, encoded.distinct())
    }

    /** Rows where the property is null. */
    public fun isNull(): Condition = Condition.IsNull(property, type, negated = false)

    /** Rows where the property is not null. */
    public fun isNotNull(): Condition = Condition.IsNull(property, type, negated = true)

    /** Sorts by the property, smallest first and nulls before every value. */
    public fun ascending(): Order = Order(property, type, descending = false)

    /** Sorts by the property, largest first and nulls after every value. */
    public fun descending(): Order = Order(property, type, descending = true)

    /** Sets the property to [value] in [Repository.update]. */
    public infix fun setTo(value: V): Assignment = Assignment(property, type, encode(value))

    private fun ordered(comparison: Comparison, value: V): Condition {
        val encoded = requireNotNull(encode(value)) { "$property ${comparison.name.lowercase()} null matches nothing; use isNull()." }
        return Condition.Compare(property, type, comparison, encoded)
    }

    override fun toString(): String = "Field($property)"

    private companion object {
        const val MAX_IN = 1000
    }
}

/** A [Field] of [V] named [property]. */
@SculkExperimental
public inline fun <reified V> field(property: String): Field<V> = Field(property, serializer())

/**
 * Rows whose text property matches [pattern] exactly in case: `%` matches any run of characters, `_`
 * one character, and `\` makes the next character literal. Pass text from players through
 * [likeLiteral] first. Throws [IllegalArgumentException] for a pattern that ends in a lone `\`.
 */
@SculkExperimental
public infix fun Field<out String?>.like(pattern: String): Condition {
    DriverSupport.globPattern(pattern)
    return Condition.Like(property, pattern)
}

/** [text] with `%`, `_` and `\` escaped, so [like] matches it literally, such as `likeLiteral(name) + "%"`. */
@SculkExperimental
public fun likeLiteral(text: String): String = buildString {
    for (char in text) {
        if (char == '%' || char == '_' || char == '\\') append('\\')
        append(char)
    }
}

internal enum class Comparison(val sql: String) {
    EQ("="),
    NE("<>"),
    LT("<"),
    LE("<="),
    GT(">"),
    GE(">="),
}

/**
 * Which rows a query, an update or a delete touches. Combine with [and] and [or]; Kotlin gives every
 * infix function the same precedence, so parenthesise each side: `(rank eq Rank.MEMBER) and (level gt 5)`.
 */
@SculkExperimental
public sealed class Condition {
    /** Rows matching both. */
    public infix fun and(other: Condition): Condition = Both(this, other)

    /** Rows matching either. */
    public infix fun or(other: Condition): Condition = Either(this, other)

    internal class Compare(val property: String, val type: ColumnType, val comparison: Comparison, val value: Any) : Condition() {
        override fun toString(): String = "$property ${comparison.sql} ?"
    }

    internal class In(val property: String, val type: ColumnType, val values: List<Any>) : Condition() {
        override fun toString(): String = "$property IN (${values.size})"
    }

    internal class Like(val property: String, val pattern: String) : Condition() {
        override fun toString(): String = "$property LIKE ?"
    }

    internal class IsNull(val property: String, val type: ColumnType, val negated: Boolean) : Condition() {
        override fun toString(): String = "$property IS ${if (negated) "NOT " else ""}NULL"
    }

    internal class Both(val left: Condition, val right: Condition) : Condition() {
        override fun toString(): String = "($left AND $right)"
    }

    internal class Either(val left: Condition, val right: Condition) : Condition() {
        override fun toString(): String = "($left OR $right)"
    }
}

/** One key of a sort, from [Field.ascending] or [Field.descending]. */
@SculkExperimental
public class Order internal constructor(internal val property: String, internal val type: ColumnType, internal val descending: Boolean) {
    override fun toString(): String = "$property ${if (descending) "DESC" else "ASC"}"
}

/** One column [Repository.update] sets, from [Field.setTo]. */
@SculkExperimental
public class Assignment internal constructor(internal val property: String, internal val type: ColumnType, internal val value: Any?) {
    override fun toString(): String = "$property = ?"
}

/**
 * Which rows [Repository.select] returns and in what order. Immutable: each function returns a new
 * query. Rows that tie on every [orderBy] key, and all rows without one, come in no particular order,
 * so [limit] and [offset] page reliably only over an order that ends in a unique property.
 */
@SculkExperimental
public class Query private constructor(
    internal val where: Condition?,
    internal val orders: List<Order>,
    internal val limit: Int?,
    internal val offset: Long,
) {
    /** This query sorted by [orders] after any keys it already had. */
    public fun orderBy(vararg orders: Order): Query = Query(where, this.orders + orders, limit, offset)

    /** This query returning at most [count] rows. Throws [IllegalArgumentException] for a negative [count]. */
    public fun limit(count: Int): Query {
        require(count >= 0) { "A limit is at least 0, but was $count." }
        return Query(where, orders, count, offset)
    }

    /** This query skipping its first [count] rows. Throws [IllegalArgumentException] for a negative [count]. */
    public fun offset(count: Long): Query {
        require(count >= 0) { "An offset is at least 0, but was $count." }
        return Query(where, orders, limit, count)
    }

    override fun toString(): String = "Query(where=$where, orderBy=$orders, limit=$limit, offset=$offset)"

    @SculkExperimental
    public companion object {
        /** Every row. */
        public fun all(): Query = Query(null, emptyList(), null, 0)

        /** The rows matching [condition]. */
        public fun where(condition: Condition): Query = Query(condition, emptyList(), null, 0)
    }
}
