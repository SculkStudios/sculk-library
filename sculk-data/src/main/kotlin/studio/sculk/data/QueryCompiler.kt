package studio.sculk.data

import java.sql.PreparedStatement

/** One `?` of a compiled statement: a value in storage form and the column type it binds as. */
internal class Parameter(val type: ColumnType, val value: Any?)

/** A statement and its parameters, in order. */
internal class Sql(val text: String, val parameters: List<Parameter>) {
    fun bind(statement: PreparedStatement) {
        parameters.forEachIndexed { index, parameter -> statement.bind(index + 1, parameter.type, parameter.value) }
    }

    override fun toString(): String = text
}

/**
 * Checks queries against an entity, for the engines and the fake alike. Every property must exist with
 * the storage type of the value it is compared with; throws [IllegalArgumentException] otherwise.
 */
internal object QueryRules {
    fun check(schema: EntitySchema<*>, condition: Condition) {
        when (condition) {
            is Condition.Compare -> schema.column(condition.property, condition.type)

            is Condition.In -> schema.column(condition.property, condition.type)

            is Condition.Like -> schema.column(condition.property, ColumnType.TEXT)

            is Condition.SameText -> schema.column(condition.property, ColumnType.TEXT)

            is Condition.IsNull -> schema.column(condition.property, condition.type)

            is Condition.Both -> {
                check(schema, condition.left)
                check(schema, condition.right)
            }

            is Condition.Either -> {
                check(schema, condition.left)
                check(schema, condition.right)
            }
        }
    }

    fun check(schema: EntitySchema<*>, query: Query) {
        query.where?.let { check(schema, it) }
        query.orders.forEach { order ->
            require(order.aggregate == null) { "A query sorts by properties; sort by ${order.aggregate} in an Aggregation." }
            schema.column(order.property, order.type)
        }
    }

    /** Checks [aggregation] against [schema]: its condition, its groups and aggregates, and that it sorts by them only. */
    fun check(schema: EntitySchema<*>, aggregation: Aggregation) {
        aggregation.where?.let { check(schema, it) }
        aggregation.groups.forEach { schema.column(it.property, it.type) }
        aggregation.values.forEach { value -> value.field?.let { schema.column(it.property, it.type) } }
        aggregation.orders.forEach { order ->
            val sorted = order.aggregate?.let { it in aggregation.values } ?: aggregation.groups.any { it.property == order.property }
            require(sorted) { "An aggregation sorts by what it groups by or computes, not by $order." }
        }
    }

    /**
     * The columns [assignments] set, checked: not the key, each once, null only where the column allows
     * it, and no [caseWhen] condition reading a property an earlier assignment sets.
     */
    fun check(schema: EntitySchema<*>, assignments: List<Assignment>): List<Column> {
        require(assignments.isNotEmpty()) { "An update sets at least one property." }
        val columns = assignments.map { schema.column(it.property, it.type) }
        require(columns.none { it === schema.key }) {
            "${schema.table}.${schema.key.name} is the key and is not updated in place; delete the row and insert it again."
        }
        require(columns.distinct().size == columns.size) { "An update sets each property once, but got $assignments." }
        assignments.zip(columns).forEachIndexed { position, (assignment, column) ->
            require(assignment.values.none { it == null } || column.nullable) {
                "${schema.table}.${column.name} is not nullable, so it cannot be set to null."
            }
            conditions(assignment).forEach { check(schema, it) }
            // MySQL and MariaDB evaluate SET left to right, so a condition would read an earlier assignment's new value there.
            val changedFirst = assignment.reads.intersect(assignments.take(position).map { it.property }.toSet())
            require(changedFirst.isEmpty()) {
                "The caseWhen setting ${assignment.property} reads $changedFirst, which an earlier assignment of the update sets; " +
                    "put the caseWhen first."
            }
        }
        return columns
    }

    private fun conditions(assignment: Assignment): List<Condition> =
        assignment.branches?.let { listOf(it.condition) + conditions(it.then) + conditions(it.otherwise) } ?: emptyList()
}

/**
 * Compiles queries over one entity's table to prepared statements. Identifiers come from the schema
 * and are quoted by the dialect; every value becomes a [Parameter], never SQL text.
 */
internal class QueryCompiler(private val dialect: Dialect, private val schema: EntitySchema<*>) {
    private val table = dialect.quote(schema.table)
    private val names = schema.columns.joinToString(", ") { dialect.quote(it.stored) }

    fun select(query: Query): Sql {
        QueryRules.check(schema, query)
        val parameters = mutableListOf<Parameter>()
        val text = buildString {
            append("SELECT ").append(names).append(" FROM ").append(table)
            query.where?.let { append(" WHERE ").append(condition(it, parameters)) }
            if (query.orders.isNotEmpty()) {
                append(" ORDER BY ")
                append(query.orders.joinToString(", ") { dialect.order(dialect.ordered(column(it.property), it.type), it.descending) })
            }
            val offset = query.offset > 0
            if (query.limit != null || offset) {
                append(' ').append(dialect.limit(query.limit != null, offset))
                query.limit?.let { parameters += Parameter(ColumnType.INTEGER, it) }
                if (offset) parameters += Parameter(ColumnType.BIGINT, query.offset)
            }
            if (query.locking) dialect.forUpdate?.let { append(' ').append(it) }
        }
        return Sql(text, parameters)
    }

    /** Selects the grouped columns, then each aggregate under an alias that its sort keys name. */
    fun aggregate(aggregation: Aggregation): Sql {
        QueryRules.check(schema, aggregation)
        val parameters = mutableListOf<Parameter>()
        val keys = aggregation.groups.map { column(it.property) }
        val aliases = aggregation.values.indices.map { dialect.quote("sculk_aggregate_${it + 1}") }
        val text = buildString {
            val computed = aggregation.values.mapIndexed { position, value -> "${expression(value)} AS ${aliases[position]}" }
            append("SELECT ").append((keys + computed).joinToString(", ")).append(" FROM ").append(table)
            aggregation.where?.let { append(" WHERE ").append(condition(it, parameters)) }
            if (keys.isNotEmpty()) append(" GROUP BY ").append(keys.joinToString(", "))
            if (aggregation.orders.isNotEmpty()) {
                append(" ORDER BY ")
                append(
                    aggregation.orders.joinToString(", ") { order ->
                        val sorted = order.aggregate?.let { aliases[aggregation.values.indexOf(it)] }
                            ?: dialect.ordered(column(order.property), order.type)
                        dialect.order(sorted, order.descending)
                    },
                )
            }
            val offset = aggregation.offset > 0
            if (aggregation.limit != null || offset) {
                append(' ').append(dialect.limit(aggregation.limit != null, offset))
                aggregation.limit?.let { parameters += Parameter(ColumnType.INTEGER, it) }
                if (offset) parameters += Parameter(ColumnType.BIGINT, aggregation.offset)
            }
        }
        return Sql(text, parameters)
    }

    // A sum of only nulls is NULL in SQL; zero is what a total of nothing is.
    private fun expression(value: Aggregate<*>): String {
        val field = value.field ?: return "COUNT(*)"
        val name = column(field.property)
        return when (value.function) {
            AggregateFunction.COUNT -> "COUNT($name)"
            AggregateFunction.COUNT_DISTINCT -> "COUNT(DISTINCT $name)"
            AggregateFunction.SUM -> "COALESCE(SUM($name), 0)"
            AggregateFunction.MIN -> "MIN(${dialect.ordered(name, field.type)})"
            AggregateFunction.MAX -> "MAX(${dialect.ordered(name, field.type)})"
        }
    }

    fun count(where: Condition): Sql = filtered("SELECT COUNT(*) FROM $table", where)

    fun exists(where: Condition): Sql {
        val filtered = filtered("SELECT 1 FROM $table", where)
        val limit = dialect.limit(limit = true, offset = false)
        return Sql("${filtered.text} $limit", filtered.parameters + Parameter(ColumnType.INTEGER, 1))
    }

    fun update(where: Condition, assignments: List<Assignment>): Sql {
        val columns = QueryRules.check(schema, assignments)
        val parameters = mutableListOf<Parameter>()
        val sets = columns.zip(assignments).joinToString(", ") { (target, assignment) ->
            "${column(target.name)} = ${value(column(target.name), assignment, parameters)}"
        }
        val filtered = filtered("UPDATE $table SET $sets", where)
        return Sql(filtered.text, parameters + filtered.parameters)
    }

    /** The rows whose key is one of [keys], in storage form, as [Condition.In] matches them. */
    fun byKeys(keys: List<Any>): Condition = Condition.In(schema.key.name, schema.key.type, keys)

    /** Sets the column [assignment] targets in every row, or only where it is null when [onlyNull]. */
    fun backfill(assignment: Assignment, onlyNull: Boolean): Sql {
        val target = QueryRules.check(schema, listOf(assignment)).single()
        val name = column(target.name)
        val parameters = mutableListOf<Parameter>()
        val text = "UPDATE $table SET $name = ${value(name, assignment, parameters)}" + if (onlyNull) " WHERE $name IS NULL" else ""
        return Sql(text, parameters)
    }

    // A null column counts as zero, so a row written before its column was added still counts.
    private fun value(name: String, assignment: Assignment, parameters: MutableList<Parameter>): String {
        assignment.branches?.let { branches ->
            val test = condition(branches.condition, parameters)
            val then = value(name, branches.then, parameters)
            return "CASE WHEN $test THEN $then ELSE ${value(name, branches.otherwise, parameters)} END"
        }
        parameters += Parameter(assignment.type, assignment.value)
        return assignment.change.operator?.let { "COALESCE($name, 0) $it ?" } ?: "?"
    }

    fun delete(where: Condition): Sql = filtered("DELETE FROM $table", where)

    private fun filtered(prefix: String, where: Condition): Sql {
        QueryRules.check(schema, where)
        val parameters = mutableListOf<Parameter>()
        return Sql("$prefix WHERE ${condition(where, parameters)}", parameters)
    }

    // QueryRules checked every property before any SQL is built.
    private fun column(property: String): String = dialect.quote(schema.column(property)?.stored ?: property)

    private fun condition(condition: Condition, parameters: MutableList<Parameter>): String = when (condition) {
        is Condition.Compare -> compare(condition, parameters)

        is Condition.In -> if (condition.values.isEmpty()) {
            "1 = 0"
        } else {
            condition.values.forEach { parameters += Parameter(condition.type, it) }
            "${column(condition.property)} IN (${condition.values.joinToString(", ") { "?" }})"
        }

        is Condition.Like -> {
            parameters += Parameter(ColumnType.TEXT, dialect.likePattern(condition.pattern))
            dialect.like(column(condition.property))
        }

        // Both sides go through the engine's own LOWER, so a letter it folds in one is folded in the other.
        is Condition.SameText -> if (condition.values.isEmpty()) {
            "1 = 0"
        } else {
            condition.values.forEach { parameters += Parameter(ColumnType.TEXT, it) }
            "LOWER(${column(condition.property)}) IN (${condition.values.joinToString(", ") { "LOWER(?)" }})"
        }

        is Condition.IsNull -> "${column(condition.property)} IS ${if (condition.negated) "NOT " else ""}NULL"

        is Condition.Both -> "(${condition(condition.left, parameters)} AND ${condition(condition.right, parameters)})"

        is Condition.Either -> "(${condition(condition.left, parameters)} OR ${condition(condition.right, parameters)})"
    }

    private fun compare(condition: Condition.Compare, parameters: MutableList<Parameter>): String {
        val name = column(condition.property)
        parameters += Parameter(condition.type, condition.value)
        return when (condition.comparison) {
            Comparison.EQ -> "$name = ?"

            // Distinct-from, so a null column counts as different, as the fake and Kotlin's != have it.
            Comparison.NE -> if (schema.column(condition.property)?.nullable == true) "($name <> ? OR $name IS NULL)" else "$name <> ?"

            else -> "${dialect.ordered(name, condition.type)} ${condition.comparison.sql} ?"
        }
    }
}
