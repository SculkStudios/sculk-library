package studio.sculk.data

import java.sql.Connection
import java.sql.DatabaseMetaData
import java.sql.SQLException
import java.sql.Types

/** What migrating one table did. */
internal class Migration(val created: Boolean, val added: List<String>, val warnings: List<String>, val indexed: List<String> = emptyList())

/**
 * Brings a table up to its entity additively: creates it, adds a nullable column for each new
 * property, creates each declared index it lacks, and never drops, renames or retypes anything. What it
 * cannot do safely becomes a warning; an index it cannot create, such as a unique one over rows that
 * already repeat, fails the migration.
 */
internal object SchemaMigrator {
    private class Existing(val name: String, val family: Family?, val notNull: Boolean, val hasDefault: Boolean)

    private enum class Family { INTEGER, DECIMAL, TEXT }

    fun migrate(connection: Connection, schema: EntitySchema<*>, statements: Statements): Migration {
        val before = columns(connection, schema.table)
        if (before.isEmpty()) {
            connection.createStatement().use { it.executeUpdate(statements.createTable) }
            val indexed = createIndexes(connection, schema, statements)
            return Migration(created = true, added = emptyList(), warnings = emptyList(), indexed = indexed)
        }
        val missing = schema.columns.filter { column -> before.none { it.name.equals(column.name, ignoreCase = true) } }
        missing.forEach { column -> addColumn(connection, schema, statements, column) }
        val warnings = buildList {
            missing.filter { !it.nullable && !it.optional }.forEach { column ->
                add(
                    "${schema.table}.${column.name} was added for a property with no default; rows already in the table " +
                        "cannot be read until it is filled. Give the property a default.",
                )
            }
            addAll(renames(schema, before, missing))
            addAll(mismatches(schema, before))
            addAll(keyWarnings(connection, schema))
        }
        val indexed = createIndexes(connection, schema, statements)
        return Migration(created = false, added = missing.map { it.name }, warnings = warnings, indexed = indexed)
    }

    // Two servers starting on one database can both see the column missing; losing that race is fine
    // when the column is there afterwards.
    private fun addColumn(connection: Connection, schema: EntitySchema<*>, statements: Statements, column: Column) {
        try {
            connection.createStatement().use { it.executeUpdate(statements.addColumn(column)) }
        } catch (error: SQLException) {
            if (columns(connection, schema.table).none { it.name.equals(column.name, ignoreCase = true) }) throw error
        }
    }

    // Found by name, then created: MySQL has no CREATE INDEX IF NOT EXISTS. Two servers starting on one
    // database can both find it missing; losing that race is fine when the index is there afterwards.
    private fun createIndexes(connection: Connection, schema: EntitySchema<*>, statements: Statements): List<String> {
        if (schema.indexes.isEmpty()) return emptyList()
        val existing = indexNames(connection, schema.table)
        val missing = schema.indexes.filter { index -> existing.none { it.equals(index.name, ignoreCase = true) } }
        missing.forEach { index ->
            try {
                connection.createStatement().use { it.executeUpdate(statements.createIndex(index)) }
            } catch (error: SQLException) {
                if (indexNames(connection, schema.table).none { it.equals(index.name, ignoreCase = true) }) throw error
            }
        }
        return missing.map { it.name }
    }

    private fun renames(schema: EntitySchema<*>, before: List<Existing>, added: List<Column>): List<String> {
        val unmodelled = before.filter { existing -> schema.columns.none { it.name.equals(existing.name, ignoreCase = true) } }
        return buildList {
            if (added.isNotEmpty() && unmodelled.isNotEmpty()) {
                add(
                    "${schema.table}: added ${added.map { it.name }} beside ${unmodelled.map { it.name }}, which the entity no longer " +
                        "has. If a property was renamed, its data is still in the old column and is not moved; rename the column " +
                        "in SQL, then restart.",
                )
            }
            unmodelled.filter { it.notNull && !it.hasDefault }.forEach { existing ->
                add(
                    "${schema.table}.${existing.name} is NOT NULL with no default and no property writes it, so every insert " +
                        "will fail. Drop the column or give it a default in SQL.",
                )
            }
        }
    }

    private fun mismatches(schema: EntitySchema<*>, before: List<Existing>): List<String> = schema.columns.mapNotNull { column ->
        val existing = before.firstOrNull { it.name.equals(column.name, ignoreCase = true) } ?: return@mapNotNull null
        val wanted = family(column.type)
        when {
            existing.family != null && existing.family != wanted ->
                "${schema.table}.${column.name} holds ${existing.family.name.lowercase()} values but the property is " +
                    "${column.type}; it is not retyped. Convert the column in SQL."

            existing.notNull && column.nullable ->
                "${schema.table}.${column.name} is NOT NULL but the property is nullable; writing null will fail. " +
                    "Allow NULL on the column in SQL."

            else -> null
        }
    }

    private fun keyWarnings(connection: Connection, schema: EntitySchema<*>): List<String> {
        val keys = primaryKey(connection, schema.table)
        if (keys.size == 1 && keys.single().equals(schema.key.name, ignoreCase = true)) return emptyList()
        return listOf(
            "${schema.table} has primary key ${keys.ifEmpty { listOf("none") }}, but the entity is keyed by ${schema.key.name}; " +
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

    /**
     * The table's columns through JDBC metadata, scoped to the connection's own catalog and schema.
     * The name is tried as given, lower and upper case, because engines fold unquoted names differently
     * and MySQL can be configured to store table names in lower case.
     */
    private fun columns(connection: Connection, table: String): List<Existing> {
        val metadata = connection.metaData
        for (candidate in candidates(table)) {
            val found = metadata.getColumns(connection.catalog, connection.schema, pattern(metadata, candidate), null).use { rows ->
                buildList {
                    while (rows.next()) {
                        add(
                            Existing(
                                name = rows.getString("COLUMN_NAME"),
                                family = family(rows.getInt("DATA_TYPE")),
                                notNull = rows.getInt("NULLABLE") == DatabaseMetaData.columnNoNulls,
                                hasDefault = rows.getString("COLUMN_DEF") != null,
                            ),
                        )
                    }
                }
            }
            if (found.isNotEmpty()) return found
        }
        return emptyList()
    }

    private fun primaryKey(connection: Connection, table: String): List<String> {
        val metadata = connection.metaData
        for (candidate in candidates(table)) {
            val found = metadata.getPrimaryKeys(connection.catalog, connection.schema, candidate).use { rows ->
                buildList { while (rows.next()) add(rows.getString("COLUMN_NAME")) }
            }
            if (found.isNotEmpty()) return found
        }
        return emptyList()
    }

    private fun indexNames(connection: Connection, table: String): List<String> {
        val metadata = connection.metaData
        for (candidate in candidates(table)) {
            val found = metadata.getIndexInfo(connection.catalog, connection.schema, candidate, false, true).use { rows ->
                buildList { while (rows.next()) rows.getString("INDEX_NAME")?.let(::add) }
            }
            if (found.isNotEmpty()) return found
        }
        return emptyList()
    }

    private fun candidates(table: String): List<String> = listOf(table, table.lowercase(), table.uppercase()).distinct()

    // Metadata takes a LIKE pattern, where an unescaped underscore matches any character.
    private fun pattern(metadata: DatabaseMetaData, name: String): String {
        val escape = metadata.searchStringEscape ?: return name
        return name.replace(escape, escape + escape).replace("_", escape + "_").replace("%", escape + "%")
    }
}
