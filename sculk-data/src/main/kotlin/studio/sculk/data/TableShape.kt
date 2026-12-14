package studio.sculk.data

import studio.sculk.annotation.SculkExperimental

/**
 * A table as the engine reports it through JDBC metadata, from [Database.inspect]. Names are as the
 * engine stores them, which may differ in case from the name asked for.
 */
@SculkExperimental
public class TableShape(
    /** The table's name as stored. */
    public val name: String,
    /** The columns, in table order. */
    public val columns: List<ColumnShape>,
    /** The primary key's columns, in key order; empty when the table has none. */
    public val primaryKey: List<String>,
    /** The indexes, including the one some engines keep for the primary key. */
    public val indexes: List<IndexShape>,
) {
    /** The column named [name], compared ignoring case as every engine resolves unquoted names; null when there is none. */
    public fun column(name: String): ColumnShape? = columns.firstOrNull { it.name.equals(name, ignoreCase = true) }

    override fun equals(other: Any?): Boolean = other is TableShape &&
        name == other.name && columns == other.columns && primaryKey == other.primaryKey && indexes == other.indexes

    override fun hashCode(): Int = listOf(name, columns, primaryKey, indexes).hashCode()

    override fun toString(): String = "TableShape($name, columns=$columns, primaryKey=$primaryKey, indexes=$indexes)"
}

/**
 * One column of a [TableShape]. [sqlType] is the `java.sql.Types` constant the driver maps it to and
 * [typeName] the engine's own name for it, such as `TEXT` or `int8`. [default] is the default
 * expression as the engine reports it, or null when the column has none.
 */
@SculkExperimental
public class ColumnShape(
    public val name: String,
    public val sqlType: Int,
    public val typeName: String,
    public val isNullable: Boolean,
    public val default: String?,
) {
    override fun equals(other: Any?): Boolean = other is ColumnShape &&
        name == other.name && sqlType == other.sqlType && typeName == other.typeName &&
        isNullable == other.isNullable && default == other.default

    override fun hashCode(): Int = listOf(name, sqlType, typeName, isNullable, default).hashCode()

    override fun toString(): String = "$name $typeName${if (isNullable) "" else " NOT NULL"}${default?.let { " DEFAULT $it" } ?: ""}"
}

/** One index of a [TableShape] over [columns], in index order. */
@SculkExperimental
public class IndexShape(public val name: String, public val columns: List<String>, public val isUnique: Boolean) {
    override fun equals(other: Any?): Boolean =
        other is IndexShape && name == other.name && columns == other.columns && isUnique == other.isUnique

    override fun hashCode(): Int = listOf(name, columns, isUnique).hashCode()

    override fun toString(): String = "${if (isUnique) "unique " else ""}$name(${columns.joinToString(", ")})"
}
