package studio.sculk.data.testing

import studio.sculk.data.Aggregate
import studio.sculk.data.AggregateFunction
import studio.sculk.data.Aggregation
import studio.sculk.data.ColumnType
import studio.sculk.data.Comparison
import studio.sculk.data.Condition
import studio.sculk.data.EntitySchema
import studio.sculk.data.Order
import studio.sculk.data.Query
import studio.sculk.data.QueryRules
import studio.sculk.data.Row

/**
 * Evaluates queries over rows in storage form as on tables Sculk creates. Text compares by code point, a
 * comparison with a null column never matches, `ne` matches null columns, nulls sort first ascending
 * and last descending, and rows that tie keep insertion order (an engine's order there is arbitrary).
 */
internal class FakeQuery(private val schema: EntitySchema<*>) {
    fun select(rows: Collection<Row>, query: Query): List<Row> {
        QueryRules.check(schema, query)
        val matched = rows.filter { row -> query.where?.let { matches(row, it) } ?: true }
        val sorted = if (query.orders.isEmpty()) matched else matched.sortedWith(comparator(query.orders))
        val skipped = sorted.drop(query.offset.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        return query.limit?.let { skipped.take(it) } ?: skipped
    }

    /**
     * One result per group, the grouped values then the computed ones, in storage form. Groups come in
     * the order their first row was inserted unless sorted, as rows that tie do in [select].
     */
    fun aggregate(rows: Collection<Row>, aggregation: Aggregation): List<List<Any?>> {
        QueryRules.check(schema, aggregation)
        val matched = rows.filter { row -> aggregation.where?.let { matches(row, it) } ?: true }
        val keys = aggregation.groups.map { index(it.property) }
        val groups = if (keys.isEmpty()) mapOf(emptyList<Any?>() to matched) else matched.groupBy { row -> keys.map { row[it] } }
        val results = groups.map { (key, members) -> key + aggregation.values.map { compute(it, members) } }
        val sorted = if (aggregation.orders.isEmpty()) {
            results
        } else {
            results.sortedWith(
                aggregation.orders.map { order ->
                    val position = order.aggregate?.let { keys.size + aggregation.values.indexOf(it) }
                        ?: aggregation.groups.indexOfFirst { it.property == order.property }
                    sorting<List<Any?>>({ it[position] }, order.descending)
                }.reduce { first, second -> first.thenComparing(second) },
            )
        }
        val skipped = sorted.drop(aggregation.offset.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        return aggregation.limit?.let { skipped.take(it) } ?: skipped
    }

    // Overflow throws, as MySQL, MariaDB and PostgreSQL fail the statement; a float adds as the double it binds as.
    private fun compute(value: Aggregate<*>, rows: List<Row>): Any? {
        val field = value.field ?: return rows.size.toLong()
        val present = rows.mapNotNull { it[index(field.property)] }
        return when (value.function) {
            AggregateFunction.COUNT -> present.size.toLong()

            AggregateFunction.COUNT_DISTINCT -> present.distinct().size.toLong()

            AggregateFunction.MIN -> present.minWithOrNull { a, b -> order(a, b) }

            AggregateFunction.MAX -> present.maxWithOrNull { a, b -> order(a, b) }

            AggregateFunction.SUM -> if (value.result == ColumnType.BIGINT) {
                present.fold(0L) { total, next -> Math.addExact(total, (next as Number).toLong()) }
            } else {
                present.sumOf { (it as Number).toDouble() }
            }
        }
    }

    private fun <R> sorting(value: (R) -> Any?, descending: Boolean): Comparator<R> {
        val ascending = Comparator<R> { left, right ->
            val a = value(left)
            val b = value(right)
            when {
                a == null && b == null -> 0
                a == null -> -1
                b == null -> 1
                else -> order(a, b)
            }
        }
        return if (descending) Comparator { left, right -> ascending.compare(right, left) } else ascending
    }

    fun matches(row: Row, condition: Condition): Boolean = when (condition) {
        is Condition.Compare -> compare(row[index(condition.property)], condition)
        is Condition.In -> row[index(condition.property)].let { value -> value != null && condition.values.any { equal(value, it) } }
        is Condition.Like -> (row[index(condition.property)] as String?)?.let { like(condition.pattern).matches(it) } ?: false
        is Condition.SameText -> condition.values.any { sameText(row[index(condition.property)] as String?, it) }
        is Condition.IsNull -> (row[index(condition.property)] == null) != condition.negated
        is Condition.Both -> matches(row, condition.left) && matches(row, condition.right)
        is Condition.Either -> matches(row, condition.left) || matches(row, condition.right)
    }

    private fun index(property: String): Int = requireNotNull(schema.column(property)).index

    private fun compare(value: Any?, condition: Condition.Compare): Boolean {
        if (value == null) return condition.comparison == Comparison.NE
        val order = order(value, condition.value)
        return when (condition.comparison) {
            Comparison.EQ -> order == 0
            Comparison.NE -> order != 0
            Comparison.LT -> order < 0
            Comparison.LE -> order <= 0
            Comparison.GT -> order > 0
            Comparison.GE -> order >= 0
        }
    }

    private fun equal(left: Any, right: Any): Boolean = order(left, right) == 0

    private fun comparator(orders: List<Order>): Comparator<Row> = orders.map { order ->
        val index = index(order.property)
        sorting<Row>({ it[index] }, order.descending)
    }.reduce { first, second -> first.thenComparing(second) }

    private companion object {
        // Storage values of one column share a type; text compares by code point as the binary collations do.
        fun order(left: Any, right: Any): Int = when (left) {
            is String -> compareCodePoints(left, right as String)
            is Boolean -> left.compareTo(right as Boolean)
            is Int -> left.compareTo((right as Number).toInt())
            is Long -> left.compareTo((right as Number).toLong())
            is Float -> left.compareTo((right as Number).toFloat())
            is Double -> left.compareTo((right as Number).toDouble())
            else -> throw IllegalStateException("FakeDatabase cannot compare a ${left::class.simpleName}.")
        }

        fun compareCodePoints(left: String, right: String): Int {
            val a = left.codePoints().toArray()
            val b = right.codePoints().toArray()
            for (i in 0 until minOf(a.size, b.size)) {
                if (a[i] != b[i]) return a[i].compareTo(b[i])
            }
            return a.size.compareTo(b.size)
        }

        // The letters every engine folds; what one does with others is its own.
        fun sameText(stored: String?, wanted: String): Boolean = stored != null && lower(stored) == lower(wanted)

        fun lower(text: String): String = buildString(text.length) { text.forEach { append(if (it in 'A'..'Z') it + ('a' - 'A') else it) } }

        fun like(pattern: String): Regex = Regex(
            buildString {
                append("(?s)")
                var escaped = false
                // By code point, so `_` and a literal match a whole character outside the Basic Multilingual Plane.
                for (codePoint in pattern.codePoints().toArray()) {
                    val literal = Regex.escape(String(Character.toChars(codePoint)))
                    when {
                        escaped -> {
                            append(literal)
                            escaped = false
                        }

                        codePoint == '\\'.code -> escaped = true

                        codePoint == '%'.code -> append(".*")

                        codePoint == '_'.code -> append('.')

                        else -> append(literal)
                    }
                }
            },
        )
    }
}
