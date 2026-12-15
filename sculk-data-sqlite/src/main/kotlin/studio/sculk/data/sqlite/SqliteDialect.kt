package studio.sculk.data.sqlite

import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException
import studio.sculk.data.ColumnType
import studio.sculk.data.Dialect
import studio.sculk.data.DriverSupport
import studio.sculk.data.Isolation
import java.sql.Connection
import java.sql.SQLException
import kotlin.time.Duration

/** SQLite 3.35 or later, for `RETURNING`; `ON CONFLICT ... DO UPDATE` needs 3.24. */
internal object SqliteDialect : Dialect {
    // SQLITE_CONSTRAINT; extended codes such as SQLITE_CONSTRAINT_PRIMARYKEY keep it in the low byte.
    private const val SQLITE_CONSTRAINT = 19
    private val BUSY_OR_LOCKED = setOf(5, 6)

    override val name: String get() = "SQLite"

    override val transactionalDdl: Boolean get() = true

    // SQLite reads a double-quoted name that matches no column as a string literal; a backticked one must exist.
    override fun quote(identifier: String): String = DriverSupport.quote(identifier, '`')

    // SQLite stores by affinity: INTEGER holds every integer width and booleans as 0 and 1, REAL is eight bytes.
    override fun columnType(type: ColumnType, key: Boolean): String = when (type) {
        ColumnType.BOOLEAN, ColumnType.INTEGER, ColumnType.BIGINT -> "INTEGER"
        ColumnType.REAL, ColumnType.DOUBLE -> "REAL"
        ColumnType.TEXT -> "TEXT"
    }

    // INTEGER PRIMARY KEY aliases the rowid; AUTOINCREMENT stops the rowid of a deleted last row being reused.
    override fun generatedKey(type: ColumnType): String {
        require(type == ColumnType.INTEGER || type == ColumnType.BIGINT) { "A generated key is an Int or a Long, not $type." }
        return "INTEGER PRIMARY KEY AUTOINCREMENT"
    }

    // SQLite changes a column only by rebuilding its table, so a default is declared only when a column is added.
    override fun setDefault(table: String, column: String, type: ColumnType, key: Boolean, value: Any): String? = null

    override fun upsert(table: String, columns: List<String>, key: String): String =
        DriverSupport.onConflictUpsert(this, table, columns, key)

    override fun insertIfAbsent(table: String, columns: List<String>): String = DriverSupport.onConflictIgnore(this, table, columns)

    // sqlite-jdbc keeps the primary code in errorCode; only the extended result code tells a repeated key from other constraints.
    override fun isDuplicateKey(error: SQLException): Boolean = when ((error as? SQLiteException)?.resultCode) {
        SQLiteErrorCode.SQLITE_CONSTRAINT_PRIMARYKEY, SQLiteErrorCode.SQLITE_CONSTRAINT_UNIQUE -> true
        else -> false
    }

    // SQLite cannot rename an index; inside the rename's transaction it is dropped and built again under the new name.
    override fun renameIndex(table: String, from: String, to: String, columns: List<String>, unique: Boolean): List<String> =
        listOf("DROP INDEX ${quote(from)}", createIndex(table, to, columns, unique))

    override fun returning(key: String): String = "RETURNING ${quote(key)}"

    override fun updateReturning(columns: List<String>): String = "RETURNING ${columns.joinToString(", ", transform = ::quote)}"

    // No row locks: an IMMEDIATE transaction holds the only write lock from its start.
    override val forUpdate: String? get() = null

    // SQLite takes OFFSET only after a LIMIT, and -1 is no limit.
    override fun limit(limit: Boolean, offset: Boolean): String = if (!limit) "LIMIT -1 OFFSET ?" else super.limit(limit, offset)

    // LIKE ignores ASCII case on SQLite, and the pragma that changes that is deprecated; GLOB is case-sensitive.
    override fun like(column: String): String = "$column GLOB ?"

    override fun likePattern(pattern: String): String = DriverSupport.globPattern(pattern)

    // The pool holds one connection, so runs in one server already take turns. Across processes each
    // script's transaction begins IMMEDIATE (Sqlite's defaults), so a second runner waits for the writer
    // and then finds the script recorded.
    override fun lockMigrations(connection: Connection, name: String, timeout: Duration): Boolean = true

    override fun unlockMigrations(connection: Connection, name: String) = Unit

    override fun isConstraintViolation(error: SQLException): Boolean =
        (error.errorCode and 0xFF) == SQLITE_CONSTRAINT || super.isConstraintViolation(error)

    // SQLITE_BUSY and SQLITE_LOCKED: another connection held the file past busy_timeout.
    override fun isConflict(error: SQLException): Boolean = (error.errorCode and 0xFF) in BUSY_OR_LOCKED || super.isConflict(error)

    // Transactions run one at a time, so every level is serializable; sqlite-jdbc refuses the names of weaker ones.
    override fun isolationLevel(isolation: Isolation): Int = Connection.TRANSACTION_SERIALIZABLE

    // sqlite-jdbc fixes Connection.setReadOnly when the file opens; the pragma refuses writes on this connection until reset.
    override fun beginReadOnly(connection: Connection) {
        connection.createStatement().use { it.execute("PRAGMA query_only = 1") }
    }

    override fun endReadOnly(connection: Connection) {
        connection.createStatement().use { it.execute("PRAGMA query_only = 0") }
    }
}
