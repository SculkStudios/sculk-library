package studio.sculk.data

import studio.sculk.annotation.SculkExperimental

/**
 * How a repository treats a table that already exists and differs from its entity. Every mode creates
 * a table that is missing, with its indexes, and every mode works out the whole change first: when any
 * part of it would be refused, nothing is changed and the repository fails with
 * [DatabaseFailure.SchemaRefused] listing every reason.
 */
@SculkExperimental
public enum class SchemaMode {
    /**
     * Adds a column for each property the table lacks and each declared index it lacks; never drops,
     * renames or retypes. Rows already in the table get a value in an added column as
     * [RepositoryOptions.addedColumns] and [RepositoryOptions.backfills] say: by default the property's
     * constant default, from a [Backfill] a value of its own, or null. An added column is `NOT NULL`
     * only with a `DEFAULT`, so code that does not know it can still insert. Rows still null in a
     * column of a property that is not nullable, such as those a column added before 6.2 left, are set
     * the same way. Refuses a property with no default and no backfill the table lacks when the table
     * already has rows, which could not be read afterwards. What it leaves alone, such as a changed
     * type, is reported as [DatabaseFailure.SchemaDrift].
     */
    EVOLVE,

    /**
     * Never changes a table that exists. Refuses when the table lacks a column or a declared index, a
     * column's type or nullability differs from its property, the primary key is not the entity's key,
     * or a column no property writes is NOT NULL with no default. Extra columns the engine can fill are
     * allowed. A MySQL or MariaDB text column shorter than a new table's is reported as
     * [DatabaseFailure.SchemaDrift], not refused.
     */
    STRICT,
}

/**
 * The column a property is stored in. The result must be a plain identifier, as property names are:
 * ASCII letters, digits and underscores, starting with a letter or an underscore, at most 63
 * characters. Two properties may not map to columns that differ only in case.
 */
@SculkExperimental
public fun interface ColumnNaming {
    /** The column storing the property serialised as [property]. */
    public fun column(property: String): String

    @SculkExperimental
    public companion object {
        /** Each property in a column of its serial name, as repositories have always stored them. */
        @JvmField
        public val PROPERTY: ColumnNaming = ColumnNaming { it }

        /**
         * Each property in a column of its serial name in lower snake case: `totalVotes` in
         * `total_votes`, `playerUUID` in `player_uuid`. For tables another program created.
         */
        @JvmField
        public val SNAKE_CASE: ColumnNaming = ColumnNaming(::snakeCase)

        private fun snakeCase(property: String): String = buildString {
            property.forEachIndexed { index, char ->
                val previous = property.getOrNull(index - 1)
                val next = property.getOrNull(index + 1)
                val boundary = char.isUpperCase() && previous != null && previous != '_' &&
                    (previous.isLowerCase() || previous.isDigit() || (previous.isUpperCase() && next?.isLowerCase() == true))
                if (boundary) append('_')
                append(char.lowercaseChar())
            }
        }
    }
}

/** How [SchemaMode.EVOLVE] gives the rows already in a table a value in a column it adds. */
@SculkExperimental
public enum class AddedColumns {
    /**
     * Rows take the property's constant default, or a [Backfill] where one is declared. A column is
     * `NOT NULL` only where the engine also takes the default as `DEFAULT`; nullable otherwise.
     */
    DEFAULT,

    /**
     * Every added column is nullable with no default, and rows already there are left null for the
     * plugin's own migration; the repository never fills them, now or on a later start. A [Backfill]
     * is ignored. Reads still give the property's default for a null.
     */
    NULLABLE,
}

/**
 * The value rows already in a table take in a column [SchemaMode.EVOLVE] adds for [property], in place
 * of the property's default. A backfill runs once, when the column is added, and again on a later
 * start only for rows still null in it, so a server stopped part-way resumes where it stopped. Once
 * the column holds no null it is never run, so keep it declared as long as older tables may open.
 *
 * On SQLite and PostgreSQL the column is added as without a backfill and filled in the same
 * transaction. On MySQL and MariaDB, whose schema changes commit one by one, it is added nullable with
 * no default, filled where null, and given the property's default last, without `NOT NULL`, so a server
 * stopped between steps leaves nulls a restart fills, never the default in place of the backfill.
 *
 * Opening a repository throws [IllegalArgumentException] for a backfill of a property the entity
 * lacks, of the key, of a nullable property, where a null cannot mark a row not yet filled, unless it
 * leaves the rows null, a second one of the same property, or one built with [Field.plus] or
 * [Field.minus], which read the column being filled.
 */
@SculkExperimental
public class Backfill private constructor(
    /** The property, by serial name as a [field] names it. */
    public val property: String,
    internal val assignment: Assignment?,
    internal val sql: String?,
) {
    /** Whether the rows are left null for the plugin's own migration. */
    public val leavesNull: Boolean get() = assignment == null && sql == null

    override fun toString(): String = when {
        assignment != null -> "Backfill($assignment)"
        sql != null -> "Backfill($property = trusted SQL ($sql))"
        else -> "Backfill($property left null)"
    }

    @SculkExperimental
    public companion object {
        /**
         * Rows take what [assignment] gives the property it sets, evaluated in the engine against each
         * row: `Backfill.of(caseWhen(field<Long>("totalVotes") gt 0L, rewarded setTo true, rewarded setTo false))`.
         * Its conditions may read only columns the table already has.
         */
        @JvmStatic
        public fun of(assignment: Assignment): Backfill = Backfill(assignment.property, assignment, null)

        /**
         * Rows take [expression], SQL the plugin writes and ships, run as `SET column = (expression)`
         * against each row. It is trusted: never build it from a value. Use it only for what [of]
         * cannot express, such as copying another column, and write it for every engine the plugin
         * supports. Throws [IllegalArgumentException] when [expression] is blank.
         */
        @JvmStatic
        public fun sql(property: String, expression: String): Backfill {
            require(expression.isNotBlank()) { "A backfill expression is not blank." }
            return Backfill(property, null, expression)
        }

        /** Rows are left null in [property]'s column, as [AddedColumns.NULLABLE] leaves every added column. */
        @JvmStatic
        public fun leaveNull(property: String): Backfill = Backfill(property, null, null)
    }
}

/**
 * Optional arguments of [Database.repository]: the [indexes] its table declares, how it treats a
 * table that differs from the entity ([schema]), the column each property is stored in
 * ([columnNames]), and the value rows already in the table take in a column [SchemaMode.EVOLVE] adds
 * ([addedColumns], [backfills], at most one backfill a property).
 */
@SculkExperimental
public class RepositoryOptions(
    public val indexes: List<TableIndex> = emptyList(),
    public val schema: SchemaMode = SchemaMode.EVOLVE,
    public val columnNames: ColumnNaming = ColumnNaming.PROPERTY,
    public val addedColumns: AddedColumns = AddedColumns.DEFAULT,
    public val backfills: List<Backfill> = emptyList(),
) {
    override fun toString(): String =
        "RepositoryOptions(indexes=$indexes, schema=$schema, addedColumns=$addedColumns, backfills=$backfills)"

    /**
     * The backfill of each column, checked against [schema]: a property it has, not the key, once
     * each, not nullable unless left null, and an assignment the property takes. Throws
     * [IllegalArgumentException] otherwise.
     */
    internal fun backfills(schema: EntitySchema<*>): Map<Column, Backfill> {
        val byColumn = backfills.associateBy { backfill ->
            requireNotNull(schema.column(backfill.property)) { "${schema.table} has no property ${backfill.property} to backfill." }
        }
        require(byColumn.size == backfills.size) { "Each property has at most one backfill, but got $backfills." }
        byColumn.forEach { (column, backfill) ->
            require(column !== schema.key) { "${schema.table}.${column.name} is the key; a row always has one." }
            require(backfill.leavesNull || !column.nullable) {
                "${schema.table}.${column.name} is nullable, so a null cannot mark a row the backfill has not reached."
            }
            backfill.assignment?.let { assignment ->
                QueryRules.check(schema, listOf(assignment))
                // The column holds its DEFAULT or null when the backfill runs, depending on the engine.
                require(!assignment.readsItself) {
                    "The backfill of ${schema.table}.${column.name} sets a value; plus and minus would read the column it fills."
                }
            }
        }
        return byColumn
    }

    @SculkExperimental
    public companion object {
        /** No indexes, [SchemaMode.EVOLVE] and [ColumnNaming.PROPERTY]: what [Database.repository] does without options. */
        @JvmField
        public val DEFAULT: RepositoryOptions = RepositoryOptions()
    }
}

/** How opening a repository gives the rows already in a table a value in [column]. */
@SculkExperimental
public class ColumnFill(public val column: String, public val source: Source) {
    /** Where the value comes from. */
    @SculkExperimental
    public enum class Source {
        /** The property's constant default, as the column's `DEFAULT` or an `UPDATE` binding it. */
        DEFAULT,

        /** The property's [Backfill]. */
        BACKFILL,

        /** None: the rows are left null, by [AddedColumns.NULLABLE] or [Backfill.leaveNull]. */
        LEFT_NULL,
    }

    override fun equals(other: Any?): Boolean = other is ColumnFill && column == other.column && source == other.source

    override fun hashCode(): Int = 31 * column.hashCode() + source.hashCode()

    override fun toString(): String = "$column ($source)"
}

/**
 * What opening a repository would do to its table, from [Database.plan], which changes nothing.
 *
 * [statements] are the SQL it would run, in order; a [studio.sculk.data.testing.FakeDatabase] runs no
 * SQL and leaves them empty. [refusals] are why it would refuse instead, and when there are any it
 * changes nothing. [drift] are the differences it would leave alone and report as
 * [DatabaseFailure.SchemaDrift] of [DatabaseFailure.SchemaDrift.Kind.DIFFERENCE]; [possibleRenames] are
 * guesses, reported as [DatabaseFailure.SchemaDrift.Kind.POSSIBLE_RENAME], that a column it adds may be
 * a renamed property whose data is still in a column the entity no longer has. A plugin that refuses on
 * [drift] still accepts a planned addition beside old columns.
 */
@SculkExperimental
public class SchemaPlan(
    /** The table, as named to [Database.plan]. */
    public val table: String,
    /** Whether the table is missing and would be created. */
    public val createsTable: Boolean,
    /** The columns that would be added to a table that exists. */
    public val addedColumns: List<String>,
    /** The indexes that would be created. */
    public val createdIndexes: List<String>,
    public val statements: List<String>,
    public val drift: List<String>,
    public val refusals: List<String>,
    /**
     * How the rows already in the table would get a value in each column that is added with a default
     * or a backfill, or that still holds nulls of a property that is not nullable, as a column added
     * before 6.2 does or one a server stopped filling part-way. An `UPDATE` in [statements] fills each
     * that the engine does not fill by its `DEFAULT`.
     */
    public val filledColumns: List<ColumnFill> = emptyList(),
    public val possibleRenames: List<String> = emptyList(),
) {
    /** Whether opening the repository would refuse, changing nothing. */
    public val isRefused: Boolean get() = refusals.isNotEmpty()

    /** Whether the table is already what the repository needs: nothing to run and nothing refused. */
    public val isCurrent: Boolean
        get() = !createsTable && addedColumns.isEmpty() && createdIndexes.isEmpty() && statements.isEmpty() && refusals.isEmpty()

    override fun toString(): String = "SchemaPlan($table, statements=$statements, drift=$drift, possibleRenames=$possibleRenames, " +
        "filledColumns=$filledColumns, refusals=$refusals)"
}
