package studio.sculk.data.mysql

import studio.sculk.data.ColumnType
import studio.sculk.data.Dialect
import studio.sculk.data.DriverSupport

/** MySQL 8.0.19 or later, for the row alias in `INSERT ... AS incoming ON DUPLICATE KEY UPDATE`. */
internal object MySqlDialect : Dialect {
    // A binary, no-pad collation compares text exactly, case and trailing spaces included, as SQLite and
    // PostgreSQL do; MySQL's default collation would make 'Steve' and 'steve ' the same key.
    private const val TEXT = "CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin"

    override val name: String get() = "MySQL"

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

    // VALUES(column) in ON DUPLICATE KEY UPDATE is deprecated since 8.0.20; the row alias replaces it.
    override fun upsert(table: String, columns: List<String>, key: String): String =
        DriverSupport.onDuplicateKeyUpsert(this, table, columns, key, rowAlias = " AS incoming") { column -> "incoming.$column" }
}
