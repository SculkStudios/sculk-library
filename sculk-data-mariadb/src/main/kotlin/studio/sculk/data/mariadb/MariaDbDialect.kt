package studio.sculk.data.mariadb

import studio.sculk.data.ColumnType
import studio.sculk.data.Dialect
import studio.sculk.data.DriverSupport
import java.sql.Connection
import java.sql.SQLException
import kotlin.time.Duration

/** MariaDB 10.5 or later, for `INSERT ... RETURNING`. */
internal object MariaDbDialect : Dialect {
    // A binary, no-pad collation compares text exactly, case and trailing spaces included, as SQLite and
    // PostgreSQL do. MariaDB has no utf8mb4_0900_bin; this is its equivalent.
    private const val TEXT = "CHARACTER SET utf8mb4 COLLATE utf8mb4_nopad_bin"

    override val name: String get() = "MariaDB"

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

    // InnoDB persists the counter since 10.2.4, so a restart does not hand out a deleted key again.
    override fun generatedKey(type: ColumnType): String {
        require(type == ColumnType.INTEGER || type == ColumnType.BIGINT) { "A generated key is an Int or a Long, not $type." }
        return "${columnType(type, key = true)} NOT NULL AUTO_INCREMENT PRIMARY KEY"
    }

    // MariaDB has no row alias for INSERT; VALUES(column) is its form and is not deprecated there.
    override fun upsert(table: String, columns: List<String>, key: String): String =
        DriverSupport.onDuplicateKeyUpsert(this, table, columns, key, rowAlias = "") { column -> "VALUES($column)" }

    override fun returning(key: String): String = "RETURNING ${quote(key)}"

    // UPDATE ... RETURNING arrived in MariaDB 13.0, past the 10.5 this dialect supports, so updates take the locked read-back.
    override fun updateReturning(columns: List<String>): String? = null

    // MariaDB takes OFFSET only after a LIMIT; this is its documented "no limit".
    override fun limit(limit: Boolean, offset: Boolean): String =
        if (!limit) "LIMIT 18446744073709551615 OFFSET ?" else super.limit(limit, offset)

    override fun lockMigrations(connection: Connection, name: String, timeout: Duration): Boolean =
        DriverSupport.getLock(connection, name, timeout)

    override fun unlockMigrations(connection: Connection, name: String) = DriverSupport.releaseLock(connection, name)

    // With innodb_snapshot_isolation MariaDB rolls back a stale locking read as ER_CHECKREAD (HY000).
    private const val ER_CHECKREAD = 1020

    override fun isConflict(error: SQLException): Boolean =
        error.errorCode == ER_CHECKREAD || DriverSupport.isLockConflict(error) || super.isConflict(error)

    override fun isDuplicateKey(error: SQLException): Boolean = DriverSupport.isDuplicateEntry(error)

    override fun renameTables(renames: List<Pair<String, String>>): String = DriverSupport.renameTables(this, renames)

    // Index names belong to their table here, so an index left with its old table's name clashes with nothing.
    override fun renameIndex(table: String, from: String, to: String, columns: List<String>, unique: Boolean): List<String> = emptyList()
}
