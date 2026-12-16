package studio.sculk.data

import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialKind
import studio.sculk.data.ColumnFill.Source.BACKFILL
import studio.sculk.data.ColumnFill.Source.DEFAULT
import studio.sculk.data.ColumnFill.Source.LEFT_NULL
import java.sql.Connection
import java.sql.DatabaseMetaData
import java.sql.SQLException
import java.sql.SQLIntegrityConstraintViolationException
import java.sql.Types

/** One statement of a plan, with the values it binds when it fills a column. */
internal class SchemaStep(val sql: String, val parameters: List<Parameter> = emptyList()) {
    constructor(sql: Sql) : this(sql.text, sql.parameters)

    fun run(connection: Connection) {
        if (parameters.isEmpty()) {
            connection.createStatement().use { it.executeUpdate(sql) }
        } else {
            connection.prepareStatement(sql).use { statement ->
                parameters.forEachIndexed { index, parameter -> statement.bind(index + 1, parameter.type, parameter.value) }
                statement.executeUpdate()
            }
        }
    }
}

/**
 * A [SchemaPlan], the [steps] its statements are, and, apart from its refusals, the unique index it
 * could not create over rows that already repeat.
 */
internal class PlannedSchema(val plan: SchemaPlan, val repeated: String?, val steps: List<SchemaStep> = emptyList()) {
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

        /** Whether the table has at least two rows. */
        fun several(): Boolean

        /** Values [columns] repeat in two rows, or null when no two rows share them. */
        fun repeated(columns: List<Column>): List<Any?>?

        /** Whether [column] holds text longer than an indexed text column takes. */
        fun overlong(column: Column): Boolean

        /** Whether [column] is null in any row. */
        fun nulls(column: Column): Boolean
    }

    /**
     * Plans [schema] against its table and applies the plan unless it is refused, returning it either
     * way; a refused plan changed nothing, and a change that would commit the transaction [connection] is in
     * is refused. A repeated unique index throws the constraint violation the
     * engine would. When [atomic], the plan runs in one transaction, and a plan that failed because
     * another server made the same change first rolls back and counts as done; [discard] then removes a
     * connection that could not roll back from the pool.
     */
    fun migrate(
        connection: Connection,
        schema: EntitySchema<*>,
        statements: Statements,
        options: RepositoryOptions,
        atomic: Boolean,
        discard: (Connection) -> Unit,
    ): SchemaPlan {
        val planned = plan(connection, schema, statements, options)
        val plan = planned.plan
        if (planned.schemaRefusals.isNotEmpty()) return plan
        planned.repeated?.let { throw SQLIntegrityConstraintViolationException(it, UNIQUE_VIOLATION) }
        if (planned.steps.isEmpty()) return plan
        if (!connection.autoCommit && !statements.transactionalDdl) {
            return plan.refusedFor(
                "${schema.table} needs a schema change, which ${statements.engine} commits at once together with " +
                    "everything written before it, so it cannot be opened for the first time inside a transaction.",
            )
        }
        if (atomic) {
            applyAtomically(connection, schema, statements, options, planned.steps, discard)
        } else {
            applyEach(connection, schema, statements, options, planned.steps)
        }
        return plan
    }

    fun plan(connection: Connection, schema: EntitySchema<*>, statements: Statements, options: RepositoryOptions): PlannedSchema =
        plan(inspect(connection, schema.table), schema, statements, options, JdbcRows(connection, statements))

    private fun applyAtomically(
        connection: Connection,
        schema: EntitySchema<*>,
        statements: Statements,
        options: RepositoryOptions,
        steps: List<SchemaStep>,
        discard: (Connection) -> Unit,
    ) {
        try {
            connection.transacting(discard) { steps.forEach { it.run(connection) } }
        } catch (error: SQLException) {
            if (!madeElsewhere(connection, schema, statements, options)) throw error
        }
    }

    private fun SchemaPlan.refusedFor(reason: String): SchemaPlan =
        SchemaPlan(table, createsTable, addedColumns, createdIndexes, statements, drift, refusals + reason, filledColumns, possibleRenames)

    // MySQL and MariaDB commit each schema change on their own, so each step stands alone.
    private fun applyEach(
        connection: Connection,
        schema: EntitySchema<*>,
        statements: Statements,
        options: RepositoryOptions,
        steps: List<SchemaStep>,
    ) {
        steps.forEach { step ->
            try {
                step.run(connection)
            } catch (error: SQLException) {
                val again = runCatching { plan(connection, schema, statements, options).plan.statements }.getOrNull()
                if (again == null || step.sql in again) throw error
            }
        }
    }

    // Two servers starting on one database can both plan the same change; losing that race is fine
    // when the table is what this one wanted afterwards.
    private fun madeElsewhere(
        connection: Connection,
        schema: EntitySchema<*>,
        statements: Statements,
        options: RepositoryOptions,
    ): Boolean = runCatching { plan(connection, schema, statements, options).plan.isCurrent }.getOrDefault(false)

    /** [schema] planned against [shape], the table as it is, or null when there is none; reads rows only through [rows]. */
    fun plan(shape: TableShape?, schema: EntitySchema<*>, statements: Statements, options: RepositoryOptions, rows: Rows): PlannedSchema {
        if (shape == null) {
            val steps = (listOf(statements.createTable) + schema.indexes.map(statements::createIndex)).map(::SchemaStep)
            val plan = SchemaPlan(
                table = schema.table,
                createsTable = true,
                addedColumns = emptyList(),
                createdIndexes = schema.indexes.map { it.name },
                statements = steps.map { it.sql },
                drift = emptyList(),
                refusals = emptyList(),
            )
            return PlannedSchema(plan, repeated = null, steps)
        }
        val missing = schema.columns.filter { shape.column(it.stored) == null }
        val missingIndexes = schema.indexes.filter { index -> shape.indexes.none { present(index, it) } }
        val differences = mismatches(schema, shape) + unwritten(schema, shape) + keyDifference(schema, shape)
        val narrowed = narrowed(schema, shape, statements)
        // MySQL and MariaDB cannot index TEXT; a column made before an index was declared over it is bounded first.
        val unbounded = if (statements.boundsIndexedText) {
            missingIndexes.flatMap { it.columns }.distinct().filter { column ->
                column.type == ColumnType.TEXT && shape.column(column.stored)?.let(::isUnboundedText) == true
            }
        } else {
            emptyList()
        }
        if (options.schema == SchemaMode.STRICT) {
            val refusals = buildList {
                missing.forEach { add("${schema.table} has no column ${it.stored} for the property ${it.name}.") }
                missingIndexes.forEach { index ->
                    add("${schema.table} has no index ${index.name} over ${index.columns.map { it.stored }}.")
                }
                unbounded.forEach { add(unindexable(schema, statements, it, shape, "the strict schema mode changes no column")) }
                addAll(differences)
            }
            return PlannedSchema(SchemaPlan(schema.table, false, emptyList(), emptyList(), emptyList(), narrowed, refusals), null)
        }
        val fills = Fills(schema, shape, statements, options, rows)
        val unreadable = missing.filter { !it.nullable && !it.optional && it !in fills.backfilled }
        val repeated = missingIndexes.filter { index -> index.unique && index.columns.all { it !in missing || it in fills.defaulted } }
            .firstNotNullOfOrNull { index -> repeatedValues(index, missing, fills.defaulted, rows)?.let { repetition(schema, index, it) } }
        val bounded = unbounded.associateWith { column ->
            val existing = shape.column(column.stored)
            // MODIFY restates the whole column, so a default it had is declared again, as the property's.
            val default = if (existing != null && hasDefault(existing)) statements.boundedDefault(column) else null
            when {
                existing != null && hasDefault(existing) && default == null -> null
                rows.overlong(column) -> null
                else -> statements.boundText(column, nullable = existing?.isNullable != false, default)
            }
        }
        val refusals = buildList {
            bounded.filterValues { it == null }.keys.forEach { column ->
                val why = when {
                    shape.column(column.stored)?.let(::hasDefault) == true && statements.boundedDefault(column) == null ->
                        "it has a default, which changing its type would drop"

                    statements.boundText(column, nullable = true) == null -> "${statements.engine} cannot change its type here"

                    else -> "it holds values longer than ${EntitySchema.MAX_TEXT_KEY} characters"
                }
                add(unindexable(schema, statements, column, shape, why))
            }
            if (unreadable.isNotEmpty() && rows.any()) {
                unreadable.forEach { column ->
                    add(
                        "${schema.table} has rows but no column ${column.stored}, and the property ${column.name} has no default, so " +
                            "no row could be read once the column was added. Give it a default or a backfill.",
                    )
                }
            }
            fills.backfilled.forEach { (column, backfill) ->
                val added = backfill.assignment?.reads.orEmpty().mapNotNull(schema::column).filter { it in missing }
                if (added.isNotEmpty() && (column in missing || column in fills.unfinished)) {
                    add(
                        "The backfill of ${schema.table}.${column.stored} reads ${added.map { it.stored }}, which this change adds " +
                            "and which hold no value yet; backfill from columns the table already has.",
                    )
                }
            }
            repeated?.let(::add)
        }
        val steps = missing.map { SchemaStep(statements.addColumn(it, bare = fills.addedBare(it))) } + fills.steps +
            bounded.values.filterNotNull().map(::SchemaStep) + missingIndexes.map { SchemaStep(statements.createIndex(it)) }
        val plan = SchemaPlan(
            table = schema.table,
            createsTable = false,
            addedColumns = missing.map { it.stored },
            createdIndexes = missingIndexes.map { it.name },
            statements = steps.map { it.sql },
            drift = differences + narrowed,
            refusals = refusals,
            filledColumns = fills.reported,
            possibleRenames = renames(schema, shape, missing),
        )
        return PlannedSchema(plan, repeated, steps)
    }

    /**
     * How the rows already in a table get a value in each column: added columns, and existing ones a
     * property that is not nullable still finds null in. A backfill on an engine whose schema changes
     * commit one by one adds its column nullable with no default, fills the nulls, and declares the
     * default last, so a server stopped between steps finds the nulls on its next start and fills them;
     * a column is never left holding the default in place of its backfill.
     */
    private class Fills(
        private val schema: EntitySchema<*>,
        shape: TableShape,
        private val statements: Statements,
        private val options: RepositoryOptions,
        rows: Rows,
    ) {
        private val missing = schema.columns.filter { shape.column(it.stored) == null }
        private val backfills = options.backfills(schema)

        /** Whether rows are left null in [column] for the plugin's own migration. */
        fun leftNull(column: Column): Boolean = options.addedColumns == AddedColumns.NULLABLE || backfills[column]?.leavesNull == true

        /** The backfill of each column that has one and is not left null. */
        val backfilled: Map<Column, Backfill> = backfills.filter { (column, _) -> !leftNull(column) }

        /** Columns added that every row already there will hold their constant default in. */
        val defaulted: Map<Column, Any> = missing.filter { !leftNull(it) && it !in backfilled }
            .mapNotNull { column -> schema.defaults[column]?.let { column to it } }.toMap()

        /** Existing nullable columns of a property that is not nullable, with a value to give, still holding nulls. */
        val unfinished: List<Column> = schema.columns.filter { column ->
            val existing = shape.column(column.stored)
            existing != null && existing.isNullable && !column.nullable && !leftNull(column) &&
                (column in backfilled || schema.defaults[column] != null) &&
                family(existing.sqlType).let { it == null || it == family(column.type) } && rows.nulls(column)
        }

        // A backfilled column gets its default once filled; until then a restart can tell the rows it has not reached.
        private val undeclared: List<Column> = backfilled.keys.filter { column ->
            if (column in missing) return@filter !statements.transactionalDdl
            val existing = shape.column(column.stored)
            existing != null && existing.isNullable && !hasDefault(existing) &&
                family(existing.sqlType).let { it == null || it == family(column.type) }
        }

        /** Whether [column] is added nullable with no default, so the rows already there hold null. */
        fun addedBare(column: Column): Boolean = leftNull(column) || (column in backfilled && !statements.transactionalDdl)

        val steps: List<SchemaStep> = buildList {
            missing.forEach { column ->
                val backfill = backfilled[column]
                // In one transaction no one sees the default the column was just added with before it is replaced.
                when {
                    backfill != null -> add(SchemaStep(statements.backfill(column, backfill, onlyNull = !statements.transactionalDdl)))
                    column in defaulted && statements.addedDefault(column) == null -> add(fillDefault(column))
                }
            }
            unfinished.forEach { column ->
                add(backfilled[column]?.let { SchemaStep(statements.backfill(column, it, onlyNull = true)) } ?: fillDefault(column))
            }
            undeclared.forEach { column -> statements.setDefault(column)?.let { add(SchemaStep(it)) } }
        }

        val reported: List<ColumnFill> = buildList {
            missing.forEach { column ->
                when {
                    leftNull(column) -> if (!column.nullable || schema.defaults[column] != null) add(fill(column, LEFT_NULL))
                    column in backfilled -> add(fill(column, BACKFILL))
                    column in defaulted -> add(fill(column, DEFAULT))
                }
            }
            unfinished.forEach { column ->
                add(fill(column, if (column in backfilled) BACKFILL else DEFAULT))
            }
        }

        private fun fillDefault(column: Column): SchemaStep =
            SchemaStep(statements.fill(column), listOf(Parameter(column.type, schema.defaults[column])))

        private fun fill(column: Column, source: ColumnFill.Source) = ColumnFill(column.stored, source)
    }

    // MariaDB reports a column with no default as having the default NULL.
    private fun hasDefault(column: ColumnShape): Boolean = column.default?.takeUnless { it.equals("NULL", ignoreCase = true) } != null

    /** Whether [existing] serves [declared]: the same columns in the same order and the same uniqueness, whatever its name. */
    private fun present(declared: SchemaIndex, existing: IndexShape): Boolean {
        if (existing.name.equals(declared.name, ignoreCase = true)) return true
        return existing.isUnique == declared.unique && existing.columns.size == declared.columns.size &&
            existing.columns.zip(declared.columns).all { (name, column) -> name.equals(column.stored, ignoreCase = true) }
    }

    /**
     * The values [index] would repeat once [missing] columns are added, each holding its [defaulted]
     * value in every row; null when no two rows would share them.
     */
    private fun repeatedValues(index: SchemaIndex, missing: List<Column>, defaulted: Map<Column, Any>, rows: Rows): List<Any?>? {
        val present = index.columns.filter { it !in missing }
        val found = if (present.isEmpty()) emptyList<Any?>().takeIf { rows.several() } else rows.repeated(present)
        val existing = found?.iterator() ?: return null
        return index.columns.map { column -> defaulted[column] ?: existing.next() }
    }

    private fun repetition(schema: EntitySchema<*>, index: SchemaIndex, values: List<Any?>): String =
        "${schema.table} cannot take the unique index ${index.name}: rows already repeat $values in ${index.columns.map { it.stored }}."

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

    /**
     * The text columns an engine that bounds indexed text holds in a bounded type though nothing indexes
     * them, as every text column was made before 6.0. Reported in every mode and refused in none: the
     * table works until a value is longer than the column.
     */
    private fun narrowed(schema: EntitySchema<*>, shape: TableShape, statements: Statements): List<String> {
        if (!statements.boundsIndexedText) return emptyList()
        val indexed = (shape.primaryKey + shape.indexes.flatMap { it.columns }).map { it.lowercase() }.toSet()
        return schema.columns.filter { column ->
            val existing = shape.column(column.stored)
            existing != null && column.type == ColumnType.TEXT && column != schema.key && column !in schema.indexedText &&
                column.stored.lowercase() !in indexed && !holdsShortText(schema, column) &&
                (existing.sqlType == Types.VARCHAR || existing.sqlType == Types.CHAR) && !isUnboundedText(existing)
        }.map { column ->
            "${schema.table}.${column.stored} is ${shape.column(column.stored)?.typeName}, but a new table keeps it as unbounded text; " +
                "writing a value longer than the column fails. Change it to ${statements.unboundedText} in SQL, keeping its " +
                "nullability and default."
        }
    }

    private fun holdsShortText(schema: EntitySchema<*>, column: Column): Boolean {
        var descriptor = schema.serializer.descriptor.getElementDescriptor(column.index)
        while (descriptor.isInline) descriptor = descriptor.getElementDescriptor(0)
        return descriptor.kind == SerialKind.ENUM || descriptor.kind == PrimitiveKind.CHAR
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

        override fun several(): Boolean = connection.prepareStatement(statements.secondRow).use { statement ->
            statement.setInt(1, 1)
            statement.setLong(2, 1)
            statement.executeQuery().use { it.next() }
        }

        override fun nulls(column: Column): Boolean = connection.prepareStatement(statements.nulls(column)).use { statement ->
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
            val pattern = DriverSupport.metadataPattern(metadata, candidate)
            val columns = metadata.getColumns(connection.catalog, connection.schema, pattern, null).use { rows ->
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

    // SQLState unique_violation, as the engines report a unique index they could not build.
    private const val UNIQUE_VIOLATION = "23505"
}
