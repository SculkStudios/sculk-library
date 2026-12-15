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
        query.orders.forEach { schema.column(it.property, it.type) }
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
