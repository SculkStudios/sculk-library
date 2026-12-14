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
     * renames or retypes. A property with a constant default gives the rows already there that value,
     * and its column is `NOT NULL` when the property is not nullable; one without a default is a
     * nullable column. Rows still null in a column of a property that is not nullable, such as those a
     * column added before 6.2 left, are set to the property's default. Refuses a property with no
     * default the table lacks when the table already has rows, which could not be read afterwards.
     * What it leaves alone, such as a changed type, is reported as [DatabaseFailure.SchemaDrift].
     */
    EVOLVE,

    /**
     * Never changes a table that exists. Refuses when the table lacks a column or a declared index, a
     * column's type or nullability differs from its property, the primary key is not the entity's key,
     * or a column no property writes is NOT NULL with no default. Extra columns the engine can fill are
     * allowed.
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

/**
 * Optional arguments of [Database.repository]: the [indexes] its table declares, how it treats a
 * table that differs from the entity ([schema]), and the column each property is stored in
 * ([columnNames]).
 */
@SculkExperimental
public class RepositoryOptions(
    public val indexes: List<TableIndex> = emptyList(),
    public val schema: SchemaMode = SchemaMode.EVOLVE,
    public val columnNames: ColumnNaming = ColumnNaming.PROPERTY,
) {
    override fun toString(): String = "RepositoryOptions(indexes=$indexes, schema=$schema)"

    @SculkExperimental
    public companion object {
        /** No indexes, [SchemaMode.EVOLVE] and [ColumnNaming.PROPERTY]: what [Database.repository] does without options. */
        @JvmField
        public val DEFAULT: RepositoryOptions = RepositoryOptions()
    }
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
     * The columns whose null rows would be set to their property's default: a column added with no
     * `DEFAULT` the engine could take, and a column of a property that is not nullable still holding
     * nulls, as one added before 6.2 does. Each is one `UPDATE` in [statements], binding the default.
     */
    public val filledColumns: List<String> = emptyList(),
    public val possibleRenames: List<String> = emptyList(),
) {
    /** Whether opening the repository would refuse, changing nothing. */
    public val isRefused: Boolean get() = refusals.isNotEmpty()

    /** Whether the table is already what the repository needs: nothing to run and nothing refused. */
    public val isCurrent: Boolean
        get() = !createsTable && addedColumns.isEmpty() && createdIndexes.isEmpty() && filledColumns.isEmpty() && refusals.isEmpty()

    override fun toString(): String = "SchemaPlan($table, statements=$statements, drift=$drift, possibleRenames=$possibleRenames, " +
        "refusals=$refusals)"
}
