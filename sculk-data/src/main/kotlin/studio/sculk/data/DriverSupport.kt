package studio.sculk.data

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DatabaseMetaData
import java.sql.SQLException
import kotlin.time.Duration

/** A repository that knows whether the caller is inside a transaction on its database; see [DriverSupport.refuseInTransaction]. */
internal interface TransactionBound {
    suspend fun refuseInTransaction(failure: () -> SculkFailure): SculkFailure?
}

/** What the driver and store modules share: server URLs, identifier quoting, the two upsert shapes, patterns and locks. */
@SculkInternal
public object DriverSupport {
    /**
     * Inside an open transaction on the database [repository] was opened on, fails that transaction with
     * [failure] and returns it; null, running nothing, anywhere else. For a module that keeps in memory
     * what it stored: a transaction that may still roll back would leave its memory ahead of the table.
     */
    public suspend fun refuseInTransaction(repository: Repository<*, *>, failure: () -> SculkFailure): SculkFailure? =
        (repository as? TransactionBound)?.refuseInTransaction(failure)

    private val HOST = Regex("[A-Za-z0-9.-]{1,253}|\\[[0-9A-Fa-f:.]{2,45}]")
    private val DATABASE = Regex("[A-Za-z0-9_-]{1,63}")

    /**
     * `jdbc:<scheme>://<host>:<port>/<database>`, or [SculkFailure.InvalidInput] naming the [engine]
     * setting that is not a plain host, port or database name. Operators type these, and anything
     * else would let a value add driver options to the URL.
     */
    public fun server(scheme: String, engine: String, host: String, port: Int, database: String): SculkResult<String> {
        if (!HOST.matches(host)) return SculkFailure.InvalidInput("$engine host", "a host name or IP address", "'$host'")
        if (port !in 1..65535) return SculkFailure.InvalidInput("$engine port", "a port from 1 to 65535", "$port")
        if (!DATABASE.matches(database)) {
            return SculkFailure.InvalidInput("$engine database", "letters, digits, '_' and '-', at most 63", "'$database'")
        }
        return SculkResult.success("jdbc:$scheme://$host:$port/$database")
    }

    /**
     * [name] as a [DatabaseMetaData] search pattern that matches only itself: metadata lookups take
     * LIKE patterns, where an unescaped underscore matches any character.
     */
    public fun metadataPattern(metadata: DatabaseMetaData, name: String): String {
        val escape = metadata.searchStringEscape ?: return name
        return name.replace(escape, escape + escape).replace("_", escape + "_").replace("%", escape + "%")
    }

    /** [identifier] in [quote] characters, with any [quote] inside doubled. */
    public fun quote(identifier: String, quote: Char): String = "$quote${identifier.replace("$quote", "$quote$quote")}$quote"

    /** The SQLite and PostgreSQL upsert: `INSERT ... ON CONFLICT (key) DO UPDATE SET c = excluded.c`. */
    public fun onConflictUpsert(dialect: Dialect, table: String, columns: List<String>, key: String): String {
        val updates = columns.filter { it != key }.joinToString(", ") { "${dialect.quote(it)} = excluded.${dialect.quote(it)}" }
        val action = if (updates.isEmpty()) "DO NOTHING" else "DO UPDATE SET $updates"
        return "INSERT INTO ${dialect.quote(table)} (${columns.joinToString(", ", transform = dialect::quote)}) " +
            "VALUES (${columns.joinToString(", ") { "?" }}) ON CONFLICT (${dialect.quote(key)}) $action"
    }

    /** The SQLite and PostgreSQL insert that skips a repeated key or unique index: `INSERT ... ON CONFLICT DO NOTHING`. */
    public fun onConflictIgnore(dialect: Dialect, table: String, columns: List<String>): String =
        "INSERT INTO ${dialect.quote(table)} (${columns.joinToString(", ", transform = dialect::quote)}) " +
            "VALUES (${columns.joinToString(", ") { "?" }}) ON CONFLICT DO NOTHING"

    /**
     * The MySQL and MariaDB duplicate-key errors: 1062, a repeated key, and 1586, the same naming the
     * key. Both report SQLState `23000`, which every other constraint shares.
     */
    public fun isDuplicateEntry(error: SQLException): Boolean =
        error.errorCode == ER_DUP_ENTRY || error.errorCode == ER_DUP_ENTRY_WITH_KEY_NAME

    private const val ER_DUP_ENTRY = 1062
    private const val ER_DUP_ENTRY_WITH_KEY_NAME = 1586

    /** The MySQL and MariaDB atomic rename of several tables: `RENAME TABLE a TO b, c TO d`, applied left to right. */
    public fun renameTables(dialect: Dialect, renames: List<Pair<String, String>>): String =
        "RENAME TABLE " + renames.joinToString(", ") { (from, to) -> "${dialect.quote(from)} TO ${dialect.quote(to)}" }

    /**
     * [pattern], in the `%`, `_` and `\` syntax of [Dialect.like], as an SQLite `GLOB` pattern, which
     * is case-sensitive where SQLite's `LIKE` is not: `*` and `?` for the wildcards, and every
     * character `GLOB` treats specially wrapped in brackets.
     */
    public fun globPattern(pattern: String): String = buildString {
        var escaped = false
        for (char in pattern) {
            when {
                escaped -> {
                    appendGlobLiteral(char)
                    escaped = false
                }

                char == '\\' -> escaped = true

                char == '%' -> append('*')

                char == '_' -> append('?')

                else -> appendGlobLiteral(char)
            }
        }
        require(!escaped) { "The pattern '$pattern' ends with an escape character; escape a literal backslash as \\\\." }
    }

    private fun StringBuilder.appendGlobLiteral(char: Char) {
        if (char == '*' || char == '?' || char == '[') append('[').append(char).append(']') else append(char)
    }

    /**
     * The MySQL and MariaDB migration lock: a server-wide named lock held by [connection]'s session,
     * named from the connection's database and [name] so two databases on one server do not share it.
     */
    public fun getLock(connection: Connection, name: String, timeout: Duration): Boolean {
        val seconds = timeout.inWholeSeconds.coerceAtLeast(1)
        return connection.prepareStatement("SELECT GET_LOCK(?, ?)").use { statement ->
            statement.setString(1, serverLockName(connection, name))
            statement.setLong(2, seconds)
            // 0 is a timeout and NULL an error; both read as 0.
            statement.executeQuery().use { result -> result.next() && result.getInt(1) == 1 }
        }
    }

    /** Releases what [getLock] took, or throws [SQLException] when the session did not hold it. */
    public fun releaseLock(connection: Connection, name: String) {
        val released = connection.prepareStatement("SELECT RELEASE_LOCK(?)").use { statement ->
            statement.setString(1, serverLockName(connection, name))
            statement.executeQuery().use { result -> result.next() && result.getInt(1) == 1 }
        }
        if (!released) throw SQLException("The migration lock '$name' was not held by this connection.")
    }

    /**
     * The MySQL and MariaDB transient lock errors: 1213, a deadlock, and 1205, a lock wait that timed
     * out, which reports SQLState `HY000` and so escapes [Dialect.isConflict]'s default. Both roll the
     * transaction back (1205 only the statement, which Sculk then rolls back with the rest).
     */
    public fun isLockConflict(error: SQLException): Boolean = error.errorCode == ER_LOCK_DEADLOCK || error.errorCode == ER_LOCK_WAIT_TIMEOUT

    private const val ER_LOCK_DEADLOCK = 1213
    private const val ER_LOCK_WAIT_TIMEOUT = 1205

    /** A 64-bit key for [name], for engines whose locks are numbered, such as PostgreSQL's advisory locks. */
    public fun lockKey(name: String): Long = ByteBuffer.wrap(sha256(name)).long

    // GET_LOCK names are server-wide and at most 64 characters.
    private fun serverLockName(connection: Connection, name: String): String =
        "sculk-" + sha256("${connection.catalog}/$name").toHexString().take(LOCK_HASH)

    private fun sha256(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))

    private const val LOCK_HASH = 48

    /**
     * The MySQL and MariaDB upsert: `INSERT ... ON DUPLICATE KEY UPDATE c = <incoming(c)>`, where
     * [incoming] names the value the insert carried for a quoted column. With no other column it
     * rewrites the key to itself, which changes nothing.
     *
     * `ON DUPLICATE KEY` also fires for a row that shares only a unique index, which an upsert must
     * refuse rather than overwrite: for a row of another key, the key's own assignment reads a subquery
     * of two rows, an error on both engines in every SQL mode. [isUpsertCollision] recognises it.
     */
    public fun onDuplicateKeyUpsert(
        dialect: Dialect,
        table: String,
        columns: List<String>,
        key: String,
        rowAlias: String,
        incoming: (String) -> String,
    ): String {
        val quoted = dialect.quote(key)
        val stored = "${dialect.quote(table)}.$quoted"
        val others = columns.filter { it != key }.map { "${dialect.quote(it)} = ${incoming(dialect.quote(it))}" }
        val guarded = "$quoted = IF($stored = ${incoming(quoted)}, $stored, (SELECT 1 UNION ALL SELECT 2))"
        val updates = if (others.isEmpty()) "$quoted = ${incoming(quoted)}" else (listOf(guarded) + others).joinToString(", ")
        return "INSERT INTO ${dialect.quote(table)} (${columns.joinToString(", ", transform = dialect::quote)}) " +
            "VALUES (${columns.joinToString(", ") { "?" }})$rowAlias ON DUPLICATE KEY UPDATE $updates"
    }

    /** Whether [error], of an [onDuplicateKeyUpsert], says the row it met has another key and shares only a unique index. */
    public fun isUpsertCollision(error: SQLException): Boolean = error.errorCode == ER_SUBQUERY_NO_1_ROW

    private const val ER_SUBQUERY_NO_1_ROW = 1242
}
