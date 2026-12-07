package studio.sculk.data

/**
 * The SQL of one repository. Identifiers come only from the validated schema and are quoted by the
 * dialect; every value is a `?` parameter.
 */
internal class Statements(private val dialect: Dialect, private val schema: EntitySchema<*>) {
    private val table = dialect.quote(schema.table)
    private val names = schema.columns.joinToString(", ") { dialect.quote(it.name) }
    private val key = dialect.quote(schema.key.name)

    val createTable: String = buildString {
        append("CREATE TABLE IF NOT EXISTS ").append(table).append(" (")
        append(schema.columns.joinToString(", ", transform = ::definition))
        append(')')
        if (dialect.tableOptions.isNotBlank()) append(' ').append(dialect.tableOptions)
    }

    val insert: String = "INSERT INTO $table ($names) VALUES (${schema.columns.joinToString(", ") { "?" }})"

    val upsert: String = dialect.upsert(schema.table, schema.columns.map { it.name }, schema.key.name)

    val findById: String = "SELECT $names FROM $table WHERE $key = ?"

    val findAll: String = "SELECT $names FROM $table"

    val count: String = "SELECT COUNT(*) FROM $table"

    val deleteById: String = "DELETE FROM $table WHERE $key = ?"

    fun findBy(column: Column, isNull: Boolean): String =
        "SELECT $names FROM $table WHERE ${dialect.quote(column.name)} ${if (isNull) "IS NULL" else "= ?"}"

    /** Added columns are nullable: rows already in the table have no value for them. */
    fun addColumn(column: Column): String =
        "ALTER TABLE $table ADD COLUMN ${dialect.quote(column.name)} ${dialect.columnType(column.type, key = false)}"

    // SQLite lets a non-INTEGER primary key hold NULL unless the column says NOT NULL.
    private fun definition(column: Column): String = buildString {
        append(dialect.quote(column.name)).append(' ').append(dialect.columnType(column.type, key = column === schema.key))
        if (!column.nullable) append(" NOT NULL")
        if (column === schema.key) append(" PRIMARY KEY")
    }
}
