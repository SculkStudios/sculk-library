package studio.sculk.data

import java.sql.Connection
import java.sql.DatabaseMetaData
import java.sql.SQLException
import java.sql.SQLIntegrityConstraintViolationException
import java.sql.Types

/** A [SchemaPlan] and, apart from its refusals, the unique index it could not create over rows that already repeat. */
internal class PlannedSchema(val plan: SchemaPlan, val repeated: String?) {
    /** Refusals other than [repeated], which fails as the constraint it is. */
    val schemaRefusals: List<String> get() = plan.refusals.filter { it != repeated }
}

/**
 * Brings a table up to its entity as its [SchemaMode] allows. The whole change is planned from the
 * table's metadata before anything runs, and nothing runs when any part of it would be refused: a
 * column added for a property with no default to a table with rows, which no read could decode, or a
 * unique index over rows that already repeat. It never drops, renames or retypes.
 */
internal object SchemaMigrator {
    private enum class Family { INTEGER, DECIMAL, TEXT }

    /** What the plan needs from the table's rows; asked only when the answer changes the plan. */
    interface Rows {
        fun any(): Boolean

        /** Values [columns] repeat in two rows, or null when no two rows share them. */
        fun repeated(columns: List<Column>): List<Any?>?

        /** Whether [column] holds text longer than an indexed text column takes. */
        fun overlong(column: Column): Boolean
    }

    /**
     * Plans [schema] against its table and applies the plan unless it is refused, returning it either
     * way; a refused plan changed nothing. A repeated unique index throws the constraint violation the
     * engine would. When [atomic], the plan runs in one transaction, and a plan that failed because
     * another server made the same change first rolls back and counts as done.
     */
    fun migrate(connection: Connection, schema: EntitySchema<*>, statements: Statements, mode: SchemaMode, atomic: Boolean): SchemaPlan {
        val planned = plan(connection, schema, statements, mode)
        val plan = planned.plan
        if (planned.schemaRefusals.isNotEmpty()) return plan
        planned.repeated?.let { throw SQLIntegrityConstraintViolationException(it, UNIQUE_VIOLATION) }
        if (plan.statements.isEmpty()) return plan
        if (atomic) applyAtomically(connection, schema, statements, mode, plan) else applyEach(connection, schema, statements, mode, plan)
        return plan
    }

    fun plan(connection: Connection, schema: EntitySchema<*>, statements: Statements, mode: SchemaMode): PlannedSchema =
        plan(inspect(connection, schema.table), schema, statements, mode, JdbcRows(connection, statements))

    private fun applyAtomically(
        connection: Connection,
        schema: EntitySchema<*>,
        statements: Statements,
        mode: SchemaMode,
        plan: SchemaPlan,
    ) {
        connection.autoCommit = false
        try {
            plan.statements.forEach { sql -> connection.createStatement().use { it.executeUpdate(sql) } }
            connection.commit()
        } catch (error: Throwable) {
            runCatching { connection.rollback() }.exceptionOrNull()?.let(error::addSuppressed)
            if (error !is SQLException || !madeElsewhere(connection, schema, statements, mode)) throw error
        } finally {
            runCatching { connection.autoCommit = true }
        }
    }

    // MySQL and MariaDB commit each schema change on their own, so each step stands alone.
    private fun applyEach(connection: Connection, schema: EntitySchema<*>, statements: Statements, mode: SchemaMode, plan: SchemaPlan) {
        plan.statements.forEach { sql ->
            try {
                connection.createStatement().use { it.executeUpdate(sql) }
            } catch (error: SQLException) {
                val again = runCatching { plan(connection, schema, statements, mode).plan.statements }.getOrNull()
                if (again == null || sql in again) throw error
            }
        }
    }

    // Two servers starting on one database can both plan the same change; losing that race is fine
    // when the table is what this one wanted afterwards.
    private fun madeElsewhere(connection: Connection, schema: EntitySchema<*>, statements: Statements, mode: SchemaMode): Boolean =
        runCatching { plan(connection, schema, statements, mode).plan.isCurrent }.getOrDefault(false)

    /** [schema] planned against [shape], the table as it is, or null when there is none; reads rows only through [rows]. */
    fun plan(shape: TableShape?, schema: EntitySchema<*>, statements: Statements, mode: SchemaMode, rows: Rows): PlannedSchema {
        if (shape == null) {
            val indexes = schema.indexes.map(statements::createIndex)
            val plan = SchemaPlan(
                table = schema.table,
                createsTable = true,
                addedColumns = emptyList(),
                createdIndexes = schema.indexes.map { it.name },
                statements = listOf(statements.createTable) + indexes,
                drift = emptyList(),
                refusals = emptyList(),
            )
            return PlannedSchema(plan, repeated = null)
        }
        val missing = schema.columns.filter { shape.column(it.stored) == null }
        val missingIndexes = schema.indexes.filter { index -> shape.indexes.none { it.name.equals(index.name, ignoreCase = true) } }
        val differences = mismatches(schema, shape) + unwritten(schema, shape) + keyDifference(schema, shape)
        // MySQL and MariaDB cannot index TEXT; a column made before an index was declared over it is bounded first.
        val unbounded = if (statements.boundsIndexedText) {
            missingIndexes.flatMap { it.columns }.distinct().filter { column ->
                column.type == ColumnType.TEXT && shape.column(column.stored)?.let(::isUnboundedText) == true
            }
        } else {
            emptyList()
        }
        if (mode == SchemaMode.STRICT) {
            val refusals = buildList {
                missing.forEach { add("${schema.table} has no column ${it.stored} for the property ${it.name}.") }
                missingIndexes.forEach { index ->
                    add("${schema.table} has no index ${index.name} over ${index.columns.map { it.stored }}.")
                }
                unbounded.forEach { add(unindexable(schema, statements, it, shape, "the strict schema mode changes no column")) }
                addAll(differences)
            }
            return PlannedSchema(SchemaPlan(schema.table, false, emptyList(), emptyList(), emptyList(), emptyList(), refusals), null)
        }
        val unreadable = missing.filter { !it.nullable && !it.optional }
        val repeated = missingIndexes.filter { index -> index.unique && index.columns.none { it in missing } }
            .firstNotNullOfOrNull { index ->
                rows.repeated(index.columns)?.let { values ->
                    "${schema.table} cannot take the unique index ${index.name}: rows already repeat $values in " +
                        "${index.columns.map { it.stored }}."
                }
            }
        val bounded = unbounded.associateWith { column ->
            val existing = shape.column(column.stored)
            when {
                existing?.default != null -> null
                rows.overlong(column) -> null
                else -> statements.boundText(column, nullable = existing?.isNullable != false)
            }
        }
        val refusals = buildList {
            bounded.filterValues { it == null }.keys.forEach { column ->
                val why = when {
                    shape.column(column.stored)?.default != null -> "it has a default, which changing its type would drop"
                    statements.boundText(column, nullable = true) == null -> "${statements.engine} cannot change its type here"
                    else -> "it holds values longer than ${EntitySchema.MAX_TEXT_KEY} characters"
                }
                add(unindexable(schema, statements, column, shape, why))
            }
            if (unreadable.isNotEmpty() && rows.any()) {
                unreadable.forEach { column ->
                    add(
                        "${schema.table} has rows but no column ${column.stored}, and the property ${column.name} has no default, so " +
                            "no row could be read once the column was added.",
                    )
                }
            }
            repeated?.let(::add)
        }
        val plan = SchemaPlan(
            table = schema.table,
            createsTable = false,
            addedColumns = missing.map { it.stored },
            createdIndexes = missingIndexes.map { it.name },
            statements = missing.map(statements::addColumn) + bounded.values.filterNotNull() +
                missingIndexes.map(statements::createIndex),
            drift = renames(schema, shape, missing) + differences,
            refusals = refusals,
        )
        return PlannedSchema(plan, repeated)
    }

    private fun isUnboundedText(column: ColumnShape): Boolean = column.sqlType == Types.LONGVARCHAR ||
        column.sqlType == Types.LONGNVARCHAR || column.sqlType == Types.CLOB || column.typeName.contains("TEXT", ignoreCase = true)

    private fun unindexable(schema: EntitySchema<*>, statements: Statements, column: Column, shape: TableShape, why: String): String {
        val nullable = shape.column(column.stored)?.isNullable != false
        return "${schema.table}.${column.stored} is unbounded text, which ${statements.engine} cannot index, and is not changed: $why. " +
            "Shorten its values to ${EntitySchema.MAX_TEXT_KEY} characters and change it to ${statements.boundedText(nullable)} " +
            "in SQL, then restart."
    }

    private fun renames(schema: EntitySchema<*>, shape: TableShape, added: List<Column>): List<String> {
        val unmodelled = unmodelled(schema, shape)
        if (added.isEmpty() || unmodelled.isEmpty()) return emptyList()
        return listOf(
            "${schema.table}: added ${added.map { it.stored }} beside ${unmodelled.map { it.name }}, which the entity no longer " +
                "has. If a property was renamed, its data is still in the old column and is not moved; rename the column " +
                "in SQL, then restart.",
        )
    }

    private fun unwritten(schema: EntitySchema<*>, shape: TableShape): List<String> =
        unmodelled(schema, shape).filter { !it.isNullable && it.default == null }.map { existing ->
            "${schema.table}.${existing.name} is NOT NULL with no default and no property writes it, so every insert " +
                "will fail. Drop the column or give it a default in SQL."
        }

    private fun unmodelled(schema: EntitySchema<*>, shape: TableShape): List<ColumnShape> =
        shape.columns.filter { existing -> schema.columns.none { it.stored.equals(existing.name, ignoreCase = true) } }

    private fun mismatches(schema: EntitySchema<*>, shape: TableShape): List<String> = schema.columns.mapNotNull { column ->
        val existing = shape.column(column.stored) ?: return@mapNotNull null
        val family = family(existing.sqlType)
        when {
            family != null && family != family(column.type) ->
                "${schema.table}.${column.stored} holds ${family.name.lowercase()} values but the property is " +
                    "${column.type}; it is not retyped. Convert the column in SQL."

            !existing.isNullable && column.nullable ->
                "${schema.table}.${column.stored} is NOT NULL but the property is nullable; writing null will fail. " +
                    "Allow NULL on the column in SQL."

            else -> null
        }
    }

    private fun keyDifference(schema: EntitySchema<*>, shape: TableShape): List<String> {
        val keys = shape.primaryKey
        if (keys.size == 1 && keys.single().equals(schema.key.stored, ignoreCase = true)) return emptyList()
        return listOf(
            "${schema.table} has primary key ${keys.ifEmpty { listOf("none") }}, but the entity is keyed by ${schema.key.stored}; " +
                "upserts and lookups by id will fail or match the wrong rows.",
        )
    }

    private fun family(type: ColumnType): Family = when (type) {
        ColumnType.BOOLEAN, ColumnType.INTEGER, ColumnType.BIGINT -> Family.INTEGER
        ColumnType.REAL, ColumnType.DOUBLE -> Family.DECIMAL
        ColumnType.TEXT -> Family.TEXT
    }

    private fun family(sqlType: Int): Family? = when (sqlType) {
        Types.BIT, Types.BOOLEAN, Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT -> Family.INTEGER
        Types.REAL, Types.FLOAT, Types.DOUBLE, Types.NUMERIC, Types.DECIMAL -> Family.DECIMAL
        Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR, Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR, Types.CLOB -> Family.TEXT
        else -> null
    }

    private class JdbcRows(private val connection: Connection, private val statements: Statements) : Rows {
        override fun any(): Boolean = connection.prepareStatement(statements.anyRow).use { statement ->
            statement.setInt(1, 1)
            statement.executeQuery().use { it.next() }
        }

        override fun repeated(columns: List<Column>): List<Any?>? =
            connection.prepareStatement(statements.repeated(columns)).use { statement ->
                statement.setInt(1, 1)
                statement.executeQuery().use { result -> if (result.next()) columns.indices.map { result.getObject(it + 1) } else null }
            }

        override fun overlong(column: Column): Boolean = connection.prepareStatement(statements.overlong(column)).use { statement ->
            statement.setInt(1, 1)
            statement.executeQuery().use { it.next() }
        }
    }

    /**
     * The table through JDBC metadata, scoped to the connection's own catalog and schema; null when it
     * does not exist. The name is tried as given, lower and upper case, because engines fold unquoted
     * names differently and MySQL can be configured to store table names in lower case.
     */
    fun inspect(connection: Connection, table: String): TableShape? {
        val metadata = connection.metaData
        for (candidate in listOf(table, table.lowercase(), table.uppercase()).distinct()) {
            var stored = candidate
            val columns = metadata.getColumns(connection.catalog, connection.schema, pattern(metadata, candidate), null).use { rows ->
                buildList {
                    while (rows.next()) {
                        stored = rows.getString("TABLE_NAME") ?: candidate
                        add(
                            ColumnShape(
                                name = rows.getString("COLUMN_NAME"),
                                sqlType = rows.getInt("DATA_TYPE"),
                                typeName = rows.getString("TYPE_NAME").orEmpty(),
                                isNullable = rows.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls,
                                default = rows.getString("COLUMN_DEF"),
                            ),
                        )
                    }
                }
            }
            if (columns.isNotEmpty()) return TableShape(stored, columns, primaryKey(connection, stored), indexes(connection, stored))
        }
        return null
    }

    private fun primaryKey(connection: Connection, table: String): List<String> =
        connection.metaData.getPrimaryKeys(connection.catalog, connection.schema, table).use { rows ->
            buildList { while (rows.next()) add(rows.getShort("KEY_SEQ") to rows.getString("COLUMN_NAME")) }
        }.sortedBy { it.first }.map { it.second }

    private fun indexes(connection: Connection, table: String): List<IndexShape> {
        class Part(val index: String, val unique: Boolean, val position: Short, val column: String)
        val parts = connection.metaData.getIndexInfo(connection.catalog, connection.schema, table, false, true).use { rows ->
            buildList {
                while (rows.next()) {
                    if (rows.getShort("TYPE") == DatabaseMetaData.tableIndexStatistic) continue
                    val index = rows.getString("INDEX_NAME") ?: continue
                    add(
                        Part(
                            index,
                            !rows.getBoolean("NON_UNIQUE"),
                            rows.getShort("ORDINAL_POSITION"),
                            rows.getString("COLUMN_NAME").orEmpty(),
                        ),
                    )
                }
            }
        }
        return parts.groupBy { it.index }.map { (name, columns) ->
            IndexShape(name, columns.sortedBy { it.position }.map { it.column }, columns.first().unique)
        }
    }

    // Metadata takes a LIKE pattern, where an unescaped underscore matches any character.
    private fun pattern(metadata: DatabaseMetaData, name: String): String {
        val escape = metadata.searchStringEscape ?: return name
        return name.replace(escape, escape + escape).replace("_", escape + "_").replace("%", escape + "%")
    }

    // SQLState unique_violation, as the engines report a unique index they could not build.
    private const val UNIQUE_VIOLATION = "23505"
}
