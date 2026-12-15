package studio.sculk.data.postgres

import studio.sculk.data.ColumnType
import studio.sculk.data.Dialect
import studio.sculk.data.DriverSupport
import java.sql.Connection
import java.sql.SQLException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** PostgreSQL 9.5 or later, for `ON CONFLICT ... DO UPDATE`. */
internal object PostgresDialect : Dialect {
    private val RETRY = 200.milliseconds

    override val name: String get() = "PostgreSQL"

    override val transactionalDdl: Boolean get() = true

    override fun quote(identifier: String): String = DriverSupport.quote(identifier, '"')

    override fun columnType(type: ColumnType, key: Boolean): String = when (type) {
        ColumnType.BOOLEAN -> "BOOLEAN"
        ColumnType.INTEGER -> "INTEGER"
        ColumnType.BIGINT -> "BIGINT"
        ColumnType.REAL -> "REAL"
        ColumnType.DOUBLE -> "DOUBLE PRECISION"
        ColumnType.TEXT -> "TEXT"
    }

    // SERIAL rather than an identity column, which needs PostgreSQL 10.
    override fun generatedKey(type: ColumnType): String = when (type) {
        ColumnType.INTEGER -> "SERIAL PRIMARY KEY"
        ColumnType.BIGINT -> "BIGSERIAL PRIMARY KEY"
        else -> throw IllegalArgumentException("A generated key is an Int or a Long, not $type.")
    }

    override fun upsert(table: String, columns: List<String>, key: String): String =
        DriverSupport.onConflictUpsert(this, table, columns, key)

    override fun insertIfAbsent(table: String, columns: List<String>): String = DriverSupport.onConflictIgnore(this, table, columns)

    override fun returning(key: String): String = "RETURNING ${quote(key)}"

    override fun updateReturning(columns: List<String>): String = "RETURNING ${columns.joinToString(", ", transform = ::quote)}"

    // The database's default collation follows the locale; "C" compares by code point as the other engines do.
    override fun ordered(column: String, type: ColumnType): String = if (type == ColumnType.TEXT) "$column COLLATE \"C\"" else column

    // PostgreSQL sorts nulls last when ascending; the other engines sort them first.
    override fun order(expression: String, descending: Boolean): String =
        if (descending) "$expression DESC NULLS LAST" else "$expression ASC NULLS FIRST"

    // Advisory locks are per database and held by the session; pg_try_ polls so the wait is bounded.
    override fun lockMigrations(connection: Connection, name: String, timeout: Duration): Boolean {
        val deadline = TimeSource.Monotonic.markNow() + timeout
        while (true) {
            if (advisory(connection, "SELECT pg_try_advisory_lock(?)", name)) return true
            if (deadline.hasPassedNow()) return false
            Thread.sleep(RETRY.inWholeMilliseconds)
        }
    }

    override fun unlockMigrations(connection: Connection, name: String) {
        if (!advisory(connection, "SELECT pg_advisory_unlock(?)", name)) {
            throw SQLException("The migration lock '$name' was not held by this connection.")
        }
    }

    private fun advisory(connection: Connection, sql: String, name: String): Boolean = connection.prepareStatement(sql).use { statement ->
        statement.setLong(1, DriverSupport.lockKey(name))
        statement.executeQuery().use { result -> result.next() && result.getBoolean(1) }
    }
}
