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
 * where a value goes, never the value.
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
     * The declared type of a column of [type]. [key] is true for the primary key column, which some
     * engines cannot index as unbounded text.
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
     * The clause appended to an insert so it returns the generated [key] as a one-column result, such
     * as `RETURNING "id"`; null when the engine reports it only through
     * [java.sql.Statement.getGeneratedKeys].
     */
    public fun returning(key: String): String?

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
}
