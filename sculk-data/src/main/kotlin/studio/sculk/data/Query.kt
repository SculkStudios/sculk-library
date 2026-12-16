package studio.sculk.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import studio.sculk.annotation.SculkExperimental
import kotlin.reflect.KProperty1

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

    /** [stored], a value of this property's column in storage form or null, as a [V]. */
    @Suppress("UNCHECKED_CAST")
    internal fun decode(stored: Any?): V = if (stored == null) null as V else decodeValue(serializer, stored)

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

    /** Rows where the property is below [value]. Text and enum names use the repository's text order. Booleans sort `false` first. */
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

    /**
     * How many different non-null values of this property each group has, or zero when it has none.
     * Like other [Repository] equality comparisons, this uses the text column's collation. On an
     * existing case-insensitive column, `Steve` and `steve` count as one. For exact matches, migrate
     * the column to `utf8mb4_0900_bin` on MySQL or `utf8mb4_nopad_bin` on MariaDB.
     */
    public fun countDistinct(): Aggregate<Long> = Aggregate(AggregateFunction.COUNT_DISTINCT, this, ColumnType.BIGINT)

    /**
     * The largest value of the property among the rows [Repository.aggregate] reads, compared as [gt]
     * compares; null when there is none or every one is null.
     */
    public fun max(): Aggregate<V?> = Aggregate(AggregateFunction.MAX, this)

    /** The smallest value of the property among the rows [Repository.aggregate] reads, as [max] takes the largest. */
    public fun min(): Aggregate<V?> = Aggregate(AggregateFunction.MIN, this)

    /** Sets the property to [value] in [Repository.update]. */
    public infix fun setTo(value: V): Assignment = Assignment(property, type, encode(value), Change.SET)

    /**
     * Adds [delta] to the property in [Repository.update], in the engine, as
     * `property = COALESCE(property, 0) + ?`: concurrent updates each apply, where a read followed by
     * [setTo] would lose all but one. A null column counts as zero, so a row written before the column
     * existed counts too. Throws [IllegalArgumentException] unless the property is a number.
     *
     * Combined with a guard it is the safe way to spend a balance:
     * `update((id eq player) and (balance ge price), balance minus price) == 1` succeeds for exactly
     * one of any number of concurrent spends that the balance covers once. Overflow fails the
     * statement, except on SQLite, which stores a floating-point result; guard against it too.
     */
    public infix fun plus(delta: V): Assignment = Assignment(property, type, arithmetic(delta, "plus"), Change.ADD)

    /** Subtracts [delta] from the property in [Repository.update], as [plus] adds it. */
    public infix fun minus(delta: V): Assignment = Assignment(property, type, arithmetic(delta, "minus"), Change.SUBTRACT)

    private fun arithmetic(delta: V, operation: String): Any {
        require(type in NUMERIC) { "$property is stored as $type; $operation applies to numbers only." }
        return requireNotNull(encode(delta)) { "$property $operation null changes nothing; pass a number." }
    }

    private fun ordered(comparison: Comparison, value: V): Condition {
        val encoded = requireNotNull(encode(value)) { "$property ${comparison.name.lowercase()} null matches nothing; use isNull()." }
        return Condition.Compare(property, type, comparison, encoded)
    }

    override fun toString(): String = "Field($property)"

    private companion object {
        val NUMERIC = setOf(ColumnType.INTEGER, ColumnType.BIGINT, ColumnType.REAL, ColumnType.DOUBLE)
    }
}

/** A [Field] of [V] named [property]. */
@SculkExperimental
public inline fun <reified V> field(property: String): Field<V> = Field(property, serializer())

/**
 * A [Field] for [property], named as the Kotlin property is, so `field(Account::balance)` has the
 * property's type and follows a rename. A property renamed with `@SerialName` is stored under that
 * name instead; name it with `field("stored_name")`, or the repository refuses the unknown column.
 */
@SculkExperimental
public inline fun <T, reified V> field(property: KProperty1<T, V>): Field<V> = Field(property.name, serializer())

/**
 * Rows whose text property matches [pattern]. Matching is case-sensitive on columns Sculk creates.
 * An existing MySQL or MariaDB column uses its own collation. `%` matches any run of characters, `_`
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

/**
 * Rows whose text property equals [value] whatever the case of the letters A to Z, so `Steve` finds
 * `steve`; never a null property. Other letters follow the engine: SQLite, and
 * PostgreSQL in the `C` locale, tell `É` from `é`, while MySQL and MariaDB do not.
 *
 * Compares `LOWER(property)`, which no index on the property itself serves, so every row is read. For
 * names looked up often, keep a lower-case copy in an indexed property and use [Field.eq] on that.
 */
@SculkExperimental
public infix fun Field<out String?>.eqIgnoreCase(value: String): Condition = Condition.SameText(property, listOf(value))

/**
 * Rows whose text property equals one of [values], compared as [eqIgnoreCase] does; none match an
 * empty collection. Throws [IllegalArgumentException] for more than 1000 values, as [Field.isIn] does.
 */
@SculkExperimental
public infix fun Field<out String?>.isInIgnoreCase(values: Collection<String>): Condition {
    require(values.size <= MAX_IN) { "isInIgnoreCase takes at most $MAX_IN values, but got ${values.size}; split the query." }
    return Condition.SameText(property, values.distinct())
}

private const val MAX_IN = 1000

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

    /** The properties this condition reads. */
    internal val properties: Set<String> get() = when (this) {
        is Compare -> setOf(property)
        is In -> setOf(property)
        is Like -> setOf(property)
        is SameText -> setOf(property)
        is IsNull -> setOf(property)
        is Both -> left.properties + right.properties
        is Either -> left.properties + right.properties
    }

    internal class Compare(val property: String, val type: ColumnType, val comparison: Comparison, val value: Any) : Condition() {
        override fun toString(): String = "$property ${comparison.sql} ?"
    }

    internal class In(val property: String, val type: ColumnType, val values: List<Any>) : Condition() {
        override fun toString(): String = "$property IN (${values.size})"
    }

    internal class Like(val property: String, val pattern: String) : Condition() {
        override fun toString(): String = "$property LIKE ?"
    }

    /** Rows whose text equals one of [values] but for the case of its letters. */
    internal class SameText(val property: String, val values: List<String>) : Condition() {
        override fun toString(): String = "LOWER($property) IN (${values.size})"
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

/**
 * One key of a sort, from [Field.ascending] or [Field.descending], or from [Aggregate.ascending] or
 * [Aggregate.descending], which only [Aggregation.orderBy] takes.
 */
@SculkExperimental
public class Order internal constructor(
    internal val property: String,
    internal val type: ColumnType,
    internal val descending: Boolean,
    internal val aggregate: Aggregate<*>? = null,
) {
    override fun toString(): String = "${aggregate ?: property} ${if (descending) "DESC" else "ASC"}"
}

/** How an [Assignment] changes its column. */
internal enum class Change(val operator: String?) {
    SET(null),
    ADD("+"),
    SUBTRACT("-"),
    CASE(null),
}

/** The branches of a [caseWhen] assignment: [then] where [condition] matches, [otherwise] elsewhere. */
internal class Branches(val condition: Condition, val then: Assignment, val otherwise: Assignment)

/** One column [Repository.update] sets, from [Field.setTo], [Field.plus], [Field.minus] or [caseWhen]. */
@SculkExperimental
public class Assignment internal constructor(
    internal val property: String,
    internal val type: ColumnType,
    internal val value: Any?,
    internal val change: Change,
    internal val branches: Branches? = null,
) {
    /** Every value this assignment can write: its own, or each branch's. */
    internal val values: List<Any?> get() = branches?.let { it.then.values + it.otherwise.values } ?: listOf(value)

    /** Whether a branch it can take reads the property it sets, as [Field.plus] and [Field.minus] do. */
    internal val readsItself: Boolean get() = branches?.let { it.then.readsItself || it.otherwise.readsItself } ?: (change.operator != null)

    /** The properties its conditions read, in every branch. */
    internal val reads: Set<String> get() = branches?.let { it.condition.properties + it.then.reads + it.otherwise.reads } ?: emptySet()

    override fun toString(): String = "$property = ${expression()}"

    private fun expression(): String = when {
        branches != null -> "CASE WHEN ${branches.condition} THEN ${branches.then.expression()} ELSE ${branches.otherwise.expression()} END"
        change.operator == null -> "?"
        else -> "COALESCE($property, 0) ${change.operator} ?"
    }
}

/**
 * Sets a property to [then] in the rows [condition] matches and to [otherwise] in the rest, in the
 * engine, as `property = CASE WHEN condition THEN ... ELSE ... END`. One statement rolls a period
 * counter over with no read first, however many servers write at once:
 * `update(uuid eq player, caseWhen(dailyKey eq today, dailyVotes plus 1, dailyVotes setTo 1), dailyKey setTo today)`.
 *
 * [then] and [otherwise] assign the same property, each from [Field.setTo], [Field.plus],
 * [Field.minus] or another [caseWhen]. [condition] reads the row as it was before the update; a row it
 * does not match, such as one where a compared column is null, takes [otherwise]. Throws
 * [IllegalArgumentException] when the branches assign different properties, and from
 * [Repository.update] when [condition] reads a property an earlier assignment of the same update sets,
 * which MySQL and MariaDB would read already changed.
 */
@SculkExperimental
public fun caseWhen(condition: Condition, then: Assignment, otherwise: Assignment): Assignment {
    require(then.property == otherwise.property && then.type == otherwise.type) {
        "caseWhen assigns one property in both branches, but got ${then.property} and ${otherwise.property}."
    }
    return Assignment(then.property, then.type, null, Change.CASE, Branches(condition, then, otherwise))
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
    internal val locking: Boolean = false,
) {
    /** This query sorted by [orders] after any keys it already had. */
    public fun orderBy(vararg orders: Order): Query = Query(where, this.orders + orders, limit, offset, locking)

    /**
     * This query locking the rows it returns until the transaction ends (`SELECT ... FOR UPDATE` on
     * MySQL, MariaDB and PostgreSQL), so a concurrent transaction that locks or changes them waits.
     * Then a read, a check and a write in one [Database.transaction] cannot interleave with another.
     * On SQLite it adds nothing: a transaction there holds the database's only write lock from its
     * start, so transactions already run one at a time. The fake serialises transactions likewise.
     *
     * Throws [IllegalStateException] from [Repository.select] outside a transaction, where the lock
     * would end with the statement and protect nothing.
     */
    public fun forUpdate(): Query = Query(where, orders, limit, offset, locking = true)

    /** This query returning at most [count] rows. Throws [IllegalArgumentException] for a negative [count]. */
    public fun limit(count: Int): Query {
        require(count >= 0) { "A limit is at least 0, but was $count." }
        return Query(where, orders, count, offset, locking)
    }

    /** This query skipping its first [count] rows. Throws [IllegalArgumentException] for a negative [count]. */
    public fun offset(count: Long): Query {
        require(count >= 0) { "An offset is at least 0, but was $count." }
        return Query(where, orders, limit, count, locking)
    }

    override fun toString(): String =
        "Query(where=$where, orderBy=$orders, limit=$limit, offset=$offset${if (locking) ", forUpdate" else ""})"

    @SculkExperimental
    public companion object {
        /** Every row. */
        public fun all(): Query = Query(null, emptyList(), null, 0)

        /** The rows matching [condition]. */
        public fun where(condition: Condition): Query = Query(condition, emptyList(), null, 0)
    }
}
