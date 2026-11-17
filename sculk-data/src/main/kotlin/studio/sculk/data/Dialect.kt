package studio.sculk.data

import studio.sculk.annotation.SculkExperimental
import java.sql.SQLException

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
 * The SQL an engine disagrees about. Driver modules implement it; repositories build every other
 * statement from [quote] and bind every value as a parameter.
 *
 * Identifiers reach a dialect already validated: ASCII letters, digits and underscores, starting
 * with a letter or underscore, at most 63 characters.
 */
@SculkExperimental
public interface Dialect {
    /** The engine's name for failures and diagnostics, such as `PostgreSQL`. */
    public val name: String

    /** Appended to `CREATE TABLE`, such as an engine or character set clause; empty for none. */
    public val tableOptions: String get() = ""

    /** [identifier] quoted, so a reserved word such as `order` is taken as a name. */
    public fun quote(identifier: String): String

    /**
     * The declared type of a column of [type]. [key] is true for the primary key column, which some
     * engines cannot index as unbounded text.
     */
    public fun columnType(type: ColumnType, key: Boolean): String

    /**
     * An insert of [columns] into [table] with one `?` per column in that order that, when a row with
     * the same [key] exists, updates every other column of that row in place. A conflicting row is
     * never deleted and re-inserted.
     */
    public fun upsert(table: String, columns: List<String>, key: String): String

    /** Whether [error] is a broken constraint, such as a duplicate primary key, rather than a failed query. */
    public fun isConstraintViolation(error: SQLException): Boolean = error.sqlState?.startsWith("23") == true
}
