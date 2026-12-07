package studio.sculk.data.postgres

import studio.sculk.data.ColumnType
import studio.sculk.data.Dialect
import studio.sculk.data.DriverSupport

/** PostgreSQL 9.5 or later, for `ON CONFLICT ... DO UPDATE`. */
internal object PostgresDialect : Dialect {
    override val name: String get() = "PostgreSQL"

    override fun quote(identifier: String): String = DriverSupport.quote(identifier, '"')

    override fun columnType(type: ColumnType, key: Boolean): String = when (type) {
        ColumnType.BOOLEAN -> "BOOLEAN"
        ColumnType.INTEGER -> "INTEGER"
        ColumnType.BIGINT -> "BIGINT"
        ColumnType.REAL -> "REAL"
        ColumnType.DOUBLE -> "DOUBLE PRECISION"
        ColumnType.TEXT -> "TEXT"
    }

    override fun upsert(table: String, columns: List<String>, key: String): String =
        DriverSupport.onConflictUpsert(this, table, columns, key)
}
