package studio.sculk.data

/**
 * The SQL of one repository. Identifiers come only from the validated schema and are quoted by the
 * dialect; every value is a `?` parameter.
 */
internal class Statements(private val dialect: Dialect, private val schema: EntitySchema<*>) {
    private val table = dialect.quote(schema.table)
    private val names = schema.columns.joinToString(", ") { dialect.quote(it.stored) }
    private val key = dialect.quote(schema.key.stored)

    val createTable: String = buildString {
        append("CREATE TABLE IF NOT EXISTS ").append(table).append(" (")
        append(schema.columns.joinToString(", ", transform = ::definition))
        append(')')
        if (dialect.tableOptions.isNotBlank()) append(' ').append(dialect.tableOptions)
    }

    val insert: String = "INSERT INTO $table ($names) VALUES (${schema.columns.joinToString(", ") { "?" }})"

    val upsert: String = dialect.upsert(schema.table, schema.columns.map { it.stored }, schema.key.stored)

    /** The dialect's insert that skips a repeated key, or null when [insert] runs behind a savepoint instead. */
    val insertIfAbsent: String? = dialect.insertIfAbsent(schema.table, schema.columns.map { it.stored })

    /** Inserts every column but the generated key, with the dialect's clause returning it when it has one. */
    val insertGenerated: String = buildString {
        val others = schema.columns.filter { it !== schema.key }
        append("INSERT INTO ").append(table).append(" (").append(others.joinToString(", ") { dialect.quote(it.stored) }).append(')')
        append(" VALUES (").append(others.joinToString(", ") { "?" }).append(')')
        dialect.returning(schema.key.stored)?.let { append(' ').append(it) }
    }

    val findById: String = "SELECT $names FROM $table WHERE $key = ?"

    val findAll: String = "SELECT $names FROM $table"

    val count: String = "SELECT COUNT(*) FROM $table"

    /** Selects one row when the table has any; one `?`, the row count 1. */
    val anyRow: String = "SELECT 1 FROM $table ${dialect.limit(limit = true, offset = false)}"

    /**
     * Selects one set of values [columns] share in two rows, with nulls left out as a unique index
     * leaves them; one `?`, the row count 1.
     */
    fun repeated(columns: List<Column>): String {
        val quoted = columns.joinToString(", ") { dialect.quote(it.stored) }
        val present = columns.joinToString(" AND ") { "${dialect.quote(it.stored)} IS NOT NULL" }
        return "SELECT $quoted FROM $table WHERE $present GROUP BY $quoted HAVING COUNT(*) > 1 " +
            dialect.limit(limit = true, offset = false)
    }

    val deleteById: String = "DELETE FROM $table WHERE $key = ?"

    fun findBy(column: Column, isNull: Boolean): String =
        "SELECT $names FROM $table WHERE ${dialect.quote(column.stored)} ${if (isNull) "IS NULL" else "= ?"}"

    /** The engine's name, for messages. */
    val engine: String get() = dialect.name

    /** Whether the engine indexes text only in a bounded type, so a plain text column must be bounded before an index holds it. */
    val boundsIndexedText: Boolean = dialect.columnType(ColumnType.TEXT, key = true) != dialect.columnType(ColumnType.TEXT, key = false)

    /** Whether a plan runs in one transaction on this engine, so no step of it is seen without the others. */
    val transactionalDdl: Boolean get() = dialect.transactionalDdl

    /** The text type of a column no index holds. */
    val unboundedText: String get() = dialect.columnType(ColumnType.TEXT, key = false)

    /** The bounded text type of an indexed column, with NOT NULL unless [nullable]. */
    fun boundedText(nullable: Boolean): String = dialect.columnType(ColumnType.TEXT, key = true) + if (nullable) "" else " NOT NULL"

    /**
     * The statement bounding [column] so an index can hold it, keeping its nullability and declaring
     * [default], a [Dialect.columnDefault] constant, when given; null when the engine cannot.
     */
    fun boundText(column: Column, nullable: Boolean, default: String? = null): String? =
        dialect.modifyColumn(schema.table, column.stored, boundedText(nullable) + (default?.let { " DEFAULT $it" } ?: ""))

    /** The `DEFAULT` constant [column]'s property's default takes once the column is bounded for an index; null without one. */
    fun boundedDefault(column: Column): String? = schema.defaults[column]?.let { dialect.columnDefault(column.type, key = true, it) }

    /**
     * Selects a row of [column] longer than a bounded text holds; one `?`, the row count 1. Run only on
     * engines that bound indexed text, MySQL and MariaDB, which both have `CHAR_LENGTH`.
     */
    fun overlong(column: Column): String = "SELECT 1 FROM $table WHERE CHAR_LENGTH(${dialect.quote(column.stored)}) > " +
        "${EntitySchema.MAX_TEXT_KEY} ${dialect.limit(limit = true, offset = false)}"

    /**
     * The `DEFAULT` constant of [column] when it is added: its property's constant default, if it has a
     * non-null one the dialect can write; null otherwise.
     */
    fun addedDefault(column: Column): String? = schema.defaults[column]?.let { value ->
        dialect.columnDefault(column.type, key = column in schema.indexedText, value)
    }

    /**
     * Adds [column], with its property's default for the rows already there when [addedDefault] gives
     * one, and then `NOT NULL` unless the property is nullable; nullable with no default otherwise, and
     * always when [bare], so the rows already there hold null.
     */
    fun addColumn(column: Column, bare: Boolean = false): String = buildString {
        append("ALTER TABLE ").append(table).append(" ADD COLUMN ").append(dialect.quote(column.stored)).append(' ')
        append(dialect.columnType(column.type, key = column in schema.indexedText))
        if (bare) return@buildString
        addedDefault(column)?.let { default ->
            if (!column.nullable) append(" NOT NULL")
            append(" DEFAULT ").append(default)
        }
    }

    /** Gives [column], which exists, its property's default as its `DEFAULT`; null when the engine cannot or there is none. */
    fun setDefault(column: Column): String? = schema.defaults[column]?.let { value ->
        dialect.setDefault(schema.table, column.stored, column.type, key = column in schema.indexedText, value)
    }

    /** Sets [column] to one `?`, its property's default, in every row where it is null. */
    fun fill(column: Column): String {
        val name = dialect.quote(column.stored)
        return "UPDATE $table SET $name = ? WHERE $name IS NULL"
    }

    /** Sets [column] by [backfill], which does not leave it null, in every row, or only where it is null when [onlyNull]. */
    fun backfill(column: Column, backfill: Backfill, onlyNull: Boolean): Sql {
        backfill.assignment?.let { return QueryCompiler(dialect, schema).backfill(it, onlyNull) }
        val name = dialect.quote(column.stored)
        return Sql("UPDATE $table SET $name = (${backfill.sql})" + if (onlyNull) " WHERE $name IS NULL" else "", emptyList())
    }

    /** Selects one row where [column] is null; one `?`, the row count 1. */
    fun nulls(column: Column): String =
        "SELECT 1 FROM $table WHERE ${dialect.quote(column.stored)} IS NULL ${dialect.limit(limit = true, offset = false)}"

    /** Selects the second row when the table has two; two `?`, the row count 1 and the offset 1. */
    val secondRow: String = "SELECT 1 FROM $table ${dialect.limit(limit = true, offset = true)}"

    fun createIndex(index: SchemaIndex): String =
        dialect.createIndex(schema.table, index.name, index.columns.map { it.stored }, index.unique)

    // SQLite lets a non-INTEGER primary key hold NULL unless the column says NOT NULL.
    private fun definition(column: Column): String {
        val name = dialect.quote(column.stored)
        if (column === schema.key && schema.generatedKey) return "$name ${dialect.generatedKey(column.type)}"
        return buildString {
            append(name).append(' ').append(dialect.columnType(column.type, key = column === schema.key || column in schema.indexedText))
            if (!column.nullable) append(" NOT NULL")
            if (column === schema.key) append(" PRIMARY KEY")
        }
    }
}
