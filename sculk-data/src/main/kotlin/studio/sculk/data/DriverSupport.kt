package studio.sculk.data

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal

/** What the driver modules share: server URLs, identifier quoting and the two upsert shapes. */
@SculkInternal
public object DriverSupport {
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

    /** [identifier] in [quote] characters, with any [quote] inside doubled. */
    public fun quote(identifier: String, quote: Char): String = "$quote${identifier.replace("$quote", "$quote$quote")}$quote"

    /** The SQLite and PostgreSQL upsert: `INSERT ... ON CONFLICT (key) DO UPDATE SET c = excluded.c`. */
    public fun onConflictUpsert(dialect: Dialect, table: String, columns: List<String>, key: String): String {
        val updates = columns.filter { it != key }.joinToString(", ") { "${dialect.quote(it)} = excluded.${dialect.quote(it)}" }
        val action = if (updates.isEmpty()) "DO NOTHING" else "DO UPDATE SET $updates"
        return "INSERT INTO ${dialect.quote(table)} (${columns.joinToString(", ", transform = dialect::quote)}) " +
            "VALUES (${columns.joinToString(", ") { "?" }}) ON CONFLICT (${dialect.quote(key)}) $action"
    }

    /**
     * The MySQL and MariaDB upsert: `INSERT ... ON DUPLICATE KEY UPDATE c = <incoming(c)>`, where
     * [incoming] names the value the insert carried for a quoted column. With no other column it
     * rewrites the key to itself, which changes nothing.
     */
    public fun onDuplicateKeyUpsert(
        dialect: Dialect,
        table: String,
        columns: List<String>,
        key: String,
        rowAlias: String,
        incoming: (String) -> String,
    ): String {
        val updated = columns.filter { it != key }.ifEmpty { listOf(key) }
        val updates = updated.joinToString(", ") { "${dialect.quote(it)} = ${incoming(dialect.quote(it))}" }
        return "INSERT INTO ${dialect.quote(table)} (${columns.joinToString(", ", transform = dialect::quote)}) " +
            "VALUES (${columns.joinToString(", ") { "?" }})$rowAlias ON DUPLICATE KEY UPDATE $updates"
    }
}
