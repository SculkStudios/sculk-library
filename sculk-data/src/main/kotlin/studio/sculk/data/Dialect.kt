package studio.sculk.data

import studio.sculk.annotation.SculkExperimental
import java.sql.Connection
import java.sql.SQLException
import kotlin.time.Duration

/** How a property is stored. Every engine maps each to one declared column type. */
@SculkExperimental
public enum class ColumnType {
    /** `Boolean`. */
    BOOLEAN,

    /** `Byte`, `Short` and `Int`. */
    INTEGER,

    /** `Long`. */
    BIGINT,

    /** `Float`. */
    REAL,

    /** `Double`. */
    DOUBLE,

    /** `String`, `Char`, and enums by serial name. Keys of this type hold at most 255 characters on every engine. */
    TEXT,
}

/**
 * The SQL an engine disagrees about. Driver modules implement it; repositories, queries and the
 * migration runner build every other statement from [quote] and bind every value as a parameter.
 *
 * Identifiers reach a dialect already validated: ASCII letters, digits and underscores, starting
 * with a letter or underscore, at most 63 characters. Every fragment a dialect returns holds a `?`
 * where a value goes, never the value, except a column's default in [columnDefault], where a schema
 * change takes no parameter.
 */
@SculkExperimental
public interface Dialect {
    /** The engine's name for failures and diagnostics, such as `PostgreSQL`. */
    public val name: String

    /** Appended to `CREATE TABLE`, such as an engine or character set clause; empty for none. */
    public val tableOptions: String get() = ""

    /**
     * Whether a schema change inside a transaction rolls back with it. When false, as on MySQL and
     * MariaDB, a migration script that fails half-way leaves the statements before the failure applied.
     */
    public val transactionalDdl: Boolean

    /** [identifier] quoted, so a reserved word such as `order` is taken as a name. */
    public fun quote(identifier: String): String

    /**
     * The declared type of a column of [type]. [key] is true for the primary key column and for a
     * column in a declared index, which some engines cannot index as unbounded text.
     */
    public fun columnType(type: ColumnType, key: Boolean): String

    /**
     * The whole definition, after the column name, of a primary key of [type] (`INTEGER` or `BIGINT`)
     * the engine fills on insert, such as `BIGSERIAL PRIMARY KEY`. A generated key is never reused
     * after its row is deleted.
     */
    public fun generatedKey(type: ColumnType): String

    /**
     * An insert of [columns] into [table] with one `?` per column in that order that, when a row with
     * the same [key] exists, updates every other column of that row in place. A conflicting row is
     * never deleted and re-inserted.
     */
    public fun upsert(table: String, columns: List<String>, key: String): String

    /**
     * An insert of [columns] into [table] with one `?` per column in that order that adds nothing, and
     * reports no row changed, when the row would repeat a primary key or unique index, such as
     * `INSERT ... ON CONFLICT DO NOTHING`; any other error still fails it. Null, the default, when the
     * engine has none: [Repository.insertIfAbsent] then runs a plain insert behind a savepoint and reads
     * an error [isDuplicateKey] accepts as "already there".
     */
    public fun insertIfAbsent(table: String, columns: List<String>): String? = null

    /**
     * Whether [error] is a repeated primary key or unique index, and nothing else. By default SQLState
     * `23505`, the standard's unique violation.
     */
    public fun isDuplicateKey(error: SQLException): Boolean = error.sqlState == "23505"

    /** A statement renaming the table [from] to [to]; by default `ALTER TABLE ... RENAME TO ...`. */
    public fun renameTable(from: String, to: String): String = "ALTER TABLE ${quote(from)} RENAME TO ${quote(to)}"

    /**
     * One statement renaming every table of [renames], from its first name to its second, in order and
     * atomically, such as MySQL's `RENAME TABLE a TO b, c TO d`; null, the default, when the engine has
     * none and [Database.renameTables] runs [renameTable] for each inside one transaction, which needs
     * [transactionalDdl].
     */
    public fun renameTables(renames: List<Pair<String, String>>): String? = null

    /**
     * The statements giving the index [from] of [table] the name [to], [columns] in order and unique
     * when [unique]; empty when the engine scopes index names to their table, so the old name can never
     * clash. By default `ALTER INDEX ... RENAME TO ...`.
     */
    public fun renameIndex(table: String, from: String, to: String, columns: List<String>, unique: Boolean): List<String> =
        listOf("ALTER INDEX ${quote(from)} RENAME TO ${quote(to)}")

    /**
     * The clause appended to an insert so it returns the generated [key] as a one-column result, such
     * as `RETURNING "id"`; null when the engine reports it only through
     * [java.sql.Statement.getGeneratedKeys].
     */
    public fun returning(key: String): String?

    /**
     * The clause appended to an `UPDATE` so it returns [columns] of every row it changed, in that
     * order and as they are after the change, such as `RETURNING "id", "coins"`; null, the default,
     * when the engine's update returns nothing. [Repository.updateAndGet] then locks the matching rows
     * with [forUpdate] in a transaction, updates them by key and reads them back.
     */
    public fun updateReturning(columns: List<String>): String? = null

    /**
     * A statement creating the index [name] on [columns] of [table], unique when [unique]. It runs
     * only once no index of that name was found, and a failure is checked against the table again, so
     * it needs no `IF NOT EXISTS`, which MySQL lacks.
     */
    public fun createIndex(table: String, name: String, columns: List<String>, unique: Boolean): String =
        "CREATE ${if (unique) "UNIQUE " else ""}INDEX ${quote(name)} ON ${quote(table)} " +
            "(${columns.joinToString(", ", transform = ::quote)})"

    /**
     * A statement changing [column] of [table] to [definition], the whole definition after the column's
     * name, such as `VARCHAR(255) NOT NULL`; null when the engine cannot. Asked only when [columnType]
     * gives indexed text another type than plain text, to bound a text column an index is declared
     * over, once no value in it is longer than the bounded type holds.
     */
    public fun modifyColumn(table: String, column: String, definition: String): String? = null

    /**
     * [value], in storage form for a column of [type] declared with [key] as [columnType] takes it,
     * written as the constant after `DEFAULT` in a column definition, where no `?` can go; null when
     * the engine cannot take it there. A column added without one stays nullable and is filled by an
     * update binding the value instead, so null costs only the `NOT NULL` and the default for later
     * inserts.
     *
     * By default `TRUE` or `FALSE`, a number as Kotlin writes it, a float widened to a double as it
     * binds, and text in single quotes with each quote doubled; null for a non-finite number and for
     * text with a backslash or a control character, which engines read differently in a literal.
     */
    public fun columnDefault(type: ColumnType, key: Boolean, value: Any): String? = when (type) {
        ColumnType.BOOLEAN -> if (value as Boolean) "TRUE" else "FALSE"

        ColumnType.INTEGER, ColumnType.BIGINT -> (value as Number).toLong().toString()

        ColumnType.REAL, ColumnType.DOUBLE -> (value as Number).toDouble().takeIf { it.isFinite() }?.toString()

        ColumnType.TEXT -> (value as String).takeIf { text -> text.none { it == '\\' || it.isISOControl() } }
            ?.let { "'${it.replace("'", "''")}'" }
    }

    /**
     * The statement giving [column] of [table], a column of [type] declared with [key], the `DEFAULT`
     * [value] in place, without touching its type, nullability or rows; null when the engine cannot,
     * as SQLite cannot, or [columnDefault] gives no constant. By default
     * `ALTER TABLE ... ALTER COLUMN ... SET DEFAULT` with the [columnDefault] constant.
     */
    public fun setDefault(table: String, column: String, type: ColumnType, key: Boolean, value: Any): String? =
        columnDefault(type, key, value)?.let { "ALTER TABLE ${quote(table)} ALTER COLUMN ${quote(column)} SET DEFAULT $it" }

    /**
     * A clause bounding a select: one `?` for the row count when [limit], then one for the rows
     * skipped when [offset]. Called only when at least one is true.
     */
    public fun limit(limit: Boolean, offset: Boolean): String = when {
        limit && offset -> "LIMIT ? OFFSET ?"
        limit -> "LIMIT ?"
        else -> "OFFSET ?"
    }

    /**
     * [column] made to compare and sort text by code point, as every supported engine's binary
     * collation does; most engines need nothing.
     */
    public fun ordered(column: String, type: ColumnType): String = column

    /**
     * The clause appended to a select so it locks the rows it returns until the transaction ends;
     * null when the engine has no row locks, as SQLite, whose transactions already run one at a time.
     */
    public val forUpdate: String? get() = "FOR UPDATE"

    /** [expression] in an `ORDER BY`, with nulls first when ascending and last when descending. */
    public fun order(expression: String, descending: Boolean): String = if (descending) "$expression DESC" else "$expression ASC"

    /**
     * A case-sensitive pattern match of [column] against one `?`, which receives [likePattern] of a
     * pattern where `%` matches any run of characters, `_` one character and `\` escapes the next.
     */
    public fun like(column: String): String = "$column LIKE ?"

    /** [pattern], in the syntax [like] describes, as the engine's match takes it. */
    public fun likePattern(pattern: String): String = pattern

    /**
     * Takes the lock that keeps two servers from migrating the database named by [name] at once,
     * waiting up to [timeout]. False when it was not free in time. The lock belongs to [connection],
     * which the runner keeps until [unlockMigrations].
     */
    public fun lockMigrations(connection: Connection, name: String, timeout: Duration): Boolean

    /** Releases what [lockMigrations] took; throws when it could not, so the connection is discarded. */
    public fun unlockMigrations(connection: Connection, name: String)

    /** Whether [error] is a broken constraint, such as a duplicate primary key, rather than a failed query. */
    public fun isConstraintViolation(error: SQLException): Boolean = error.sqlState?.startsWith("23") == true

    /**
     * Whether [error] means the engine gave up the transaction so another could finish, a deadlock or
     * a serialization failure, after which the same transaction run again may well succeed. By
     * default SQLState `40001` (serialization failure, and MySQL's deadlock) and `40P01`
     * (PostgreSQL's deadlock).
     */
    public fun isConflict(error: SQLException): Boolean = error.sqlState == "40001" || error.sqlState == "40P01"

    /**
     * The `java.sql.Connection` isolation constant this engine runs for [isolation]: the level asked
     * for, or a stronger one the engine has instead.
     */
    public fun isolationLevel(isolation: Isolation): Int = when (isolation) {
        Isolation.READ_COMMITTED -> Connection.TRANSACTION_READ_COMMITTED
        Isolation.REPEATABLE_READ -> Connection.TRANSACTION_REPEATABLE_READ
        Isolation.SERIALIZABLE -> Connection.TRANSACTION_SERIALIZABLE
    }

    /**
     * Makes the transaction [connection] has just begun refuse writes, before its first statement. By
     * default `SET TRANSACTION READ ONLY`, which lasts until the transaction ends.
     */
    public fun beginReadOnly(connection: Connection) {
        connection.createStatement().use { it.execute("SET TRANSACTION READ ONLY") }
    }

    /** Undoes [beginReadOnly] after the transaction ended, before [connection] returns to the pool; nothing by default. */
    public fun endReadOnly(connection: Connection) {}
}
