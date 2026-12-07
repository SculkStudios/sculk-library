package studio.sculk.data.mariadb

import studio.sculk.data.ColumnType
import studio.sculk.data.Dialect
import studio.sculk.data.DriverSupport

/** MariaDB 10.5 or later. */
internal object MariaDbDialect : Dialect {
    // A binary, no-pad collation compares text exactly, case and trailing spaces included, as SQLite and
    // PostgreSQL do. MariaDB has no utf8mb4_0900_bin; this is its equivalent.
    private const val TEXT = "CHARACTER SET utf8mb4 COLLATE utf8mb4_nopad_bin"

    override val name: String get() = "MariaDB"

    override val tableOptions: String get() = "ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"

    override fun quote(identifier: String): String = DriverSupport.quote(identifier, '`')

    // An indexed column needs a bounded type, so a text key is VARCHAR(255): 1020 bytes in utf8mb4, under InnoDB's 3072.
    override fun columnType(type: ColumnType, key: Boolean): String = when (type) {
        ColumnType.BOOLEAN -> "BOOLEAN"
        ColumnType.INTEGER -> "INT"
        ColumnType.BIGINT -> "BIGINT"
        ColumnType.REAL -> "FLOAT"
        ColumnType.DOUBLE -> "DOUBLE"
        ColumnType.TEXT -> if (key) "VARCHAR(255) $TEXT" else "TEXT $TEXT"
    }

    // MariaDB has no row alias for INSERT; VALUES(column) is its form and is not deprecated there.
    override fun upsert(table: String, columns: List<String>, key: String): String =
        DriverSupport.onDuplicateKeyUpsert(this, table, columns, key, rowAlias = "") { column -> "VALUES($column)" }
}
