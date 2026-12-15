package studio.sculk.data.mysql

import studio.sculk.data.ColumnType
import studio.sculk.data.Dialect
import studio.sculk.data.DriverSupport
import java.sql.Connection
import java.sql.SQLException
import kotlin.time.Duration

/** MySQL 8.0.19 or later, for the row alias in `INSERT ... AS incoming ON DUPLICATE KEY UPDATE`. */
internal object MySqlDialect : Dialect {
    // A binary, no-pad collation compares text exactly, case and trailing spaces included, as SQLite and
    // PostgreSQL do; MySQL's default collation would make 'Steve' and 'steve ' the same key.
    private const val TEXT = "CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin"

    override val name: String get() = "MySQL"

    override val tableOptions: String get() = "ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"

    // Every DDL statement commits implicitly.
    override val transactionalDdl: Boolean get() = false

    override fun quote(identifier: String): String = DriverSupport.quote(identifier, '`')

    override fun modifyColumn(table: String, column: String, definition: String): String =
        "ALTER TABLE ${quote(table)} MODIFY COLUMN ${quote(column)} $definition"

    // An indexed column needs a bounded type, so a text key is VARCHAR(255): 1020 bytes in utf8mb4, under InnoDB's 3072.
    override fun columnType(type: ColumnType, key: Boolean): String = when (type) {
        ColumnType.BOOLEAN -> "BOOLEAN"
        ColumnType.INTEGER -> "INT"
        ColumnType.BIGINT -> "BIGINT"
        ColumnType.REAL -> "FLOAT"
        ColumnType.DOUBLE -> "DOUBLE"
        ColumnType.TEXT -> if (key) "VARCHAR(255) $TEXT" else "TEXT $TEXT"
    }

    // TEXT takes a default only written as an expression, in parentheses, since 8.0.13.
    override fun columnDefault(type: ColumnType, key: Boolean, value: Any): String? =
        super.columnDefault(type, key, value)?.let { if (type == ColumnType.TEXT && !key) "($it)" else it }

    // ALTER COLUMN is kept to the literal form; a TEXT column added for a backfill stays nullable without a default instead.
    override fun setDefault(table: String, column: String, type: ColumnType, key: Boolean, value: Any): String? =
        if (type == ColumnType.TEXT && !key) null else super.setDefault(table, column, type, key, value)

    // InnoDB persists the counter since 8.0, so a restart does not hand out a deleted key again.
    override fun generatedKey(type: ColumnType): String {
        require(type == ColumnType.INTEGER || type == ColumnType.BIGINT) { "A generated key is an Int or a Long, not $type." }
        return "${columnType(type, key = true)} NOT NULL AUTO_INCREMENT PRIMARY KEY"
    }

    // VALUES(column) in ON DUPLICATE KEY UPDATE is deprecated since 8.0.20; the row alias replaces it.
    override fun upsert(table: String, columns: List<String>, key: String): String =
        DriverSupport.onDuplicateKeyUpsert(this, table, columns, key, rowAlias = " AS incoming") { column -> "incoming.$column" }

    // MySQL has no RETURNING; Connector/J reports the AUTO_INCREMENT value as a generated key.
    override fun returning(key: String): String? = null

    // No UPDATE ... RETURNING either, so updates that return their rows take the locked read-back.
    override fun updateReturning(columns: List<String>): String? = null

    // MySQL takes OFFSET only after a LIMIT; this is its documented "no limit".
    override fun limit(limit: Boolean, offset: Boolean): String =
        if (!limit) "LIMIT 18446744073709551615 OFFSET ?" else super.limit(limit, offset)

    override fun lockMigrations(connection: Connection, name: String, timeout: Duration): Boolean =
        DriverSupport.getLock(connection, name, timeout)

    override fun unlockMigrations(connection: Connection, name: String) = DriverSupport.releaseLock(connection, name)

    override fun isConflict(error: SQLException): Boolean = DriverSupport.isLockConflict(error) || super.isConflict(error)

    override fun isDuplicateKey(error: SQLException): Boolean = DriverSupport.isDuplicateEntry(error)

    override fun renameTables(renames: List<Pair<String, String>>): String = DriverSupport.renameTables(this, renames)

    // Index names belong to their table here, so an index left with its old table's name clashes with nothing.
    override fun renameIndex(table: String, from: String, to: String, columns: List<String>, unique: Boolean): List<String> = emptyList()
}
