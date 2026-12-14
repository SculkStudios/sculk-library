package studio.sculk.data.sqlite

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.data.ColumnType
import java.nio.file.Path
import java.sql.Driver
import java.sql.SQLException
import java.util.Properties
import kotlin.time.Duration.Companion.seconds

class SqliteTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `a database always gets one connection because SQLite has one writer`() {
        val config = Sqlite.prepare(Sqlite.file(directory.resolve("a.db")).with { maximumPoolSize = 8 })

        assertEquals(1, config.maximumPoolSize)
    }

    @Test
    fun `every connection runs with a write-ahead log, foreign keys and the configured busy timeout`() {
        val config = Sqlite.prepare(Sqlite.file(directory.resolve("a.db"), busyTimeout = 7.seconds))
        val driver = Class.forName(Sqlite.driverClassName).getDeclaredConstructor().newInstance() as Driver

        driver.connect(config.url, Properties().apply { putAll(config.properties) }).use { connection ->
            fun pragma(name: String) = connection.createStatement().use { statement ->
                statement.executeQuery("PRAGMA $name").use { result ->
                    result.next()
                    result.getString(1)
                }
            }
            assertEquals("wal", pragma("journal_mode"))
            assertEquals("7000", pragma("busy_timeout"))
            assertEquals("1", pragma("foreign_keys"))
            assertEquals("1", pragma("synchronous"))
        }
    }

    @Test
    fun `settings the config makes win over the defaults`() {
        val config = Sqlite.prepare(Sqlite.file(directory.resolve("a.db")).with { properties = mapOf("journal_mode" to "DELETE") })

        assertEquals("DELETE", config.properties["journal_mode"])
        assertEquals("true", config.properties["foreign_keys"])
    }

    @Test
    fun `columns use SQLite's storage classes`() {
        assertEquals("INTEGER", SqliteDialect.columnType(ColumnType.BOOLEAN, key = false))
        assertEquals("INTEGER", SqliteDialect.columnType(ColumnType.BIGINT, key = true))
        assertEquals("REAL", SqliteDialect.columnType(ColumnType.REAL, key = false))
        assertEquals("TEXT", SqliteDialect.columnType(ColumnType.TEXT, key = true))
    }

    @Test
    fun `the upsert updates in place on a key conflict`() {
        assertEquals(
            "INSERT INTO \"t\" (\"id\", \"a\") VALUES (?, ?) ON CONFLICT (\"id\") DO UPDATE SET \"a\" = excluded.\"a\"",
            SqliteDialect.upsert("t", listOf("id", "a"), "id"),
        )
        assertEquals(
            "INSERT INTO \"t\" (\"id\") VALUES (?) ON CONFLICT (\"id\") DO NOTHING",
            SqliteDialect.upsert("t", listOf("id"), "id"),
        )
    }

    @Test
    fun `generated keys alias the rowid without reuse and come back through RETURNING`() {
        assertEquals("INTEGER PRIMARY KEY AUTOINCREMENT", SqliteDialect.generatedKey(ColumnType.BIGINT))
        assertEquals("RETURNING \"id\"", SqliteDialect.returning("id"))
    }

    @Test
    fun `an offset without a limit uses SQLite's no-limit form`() {
        assertEquals("LIMIT -1 OFFSET ?", SqliteDialect.limit(limit = false, offset = true))
        assertEquals("LIMIT ? OFFSET ?", SqliteDialect.limit(limit = true, offset = true))
    }

    @Test
    fun `like becomes a case-sensitive GLOB with GLOB's own wildcards escaped`() {
        assertEquals("\"name\" GLOB ?", SqliteDialect.like("\"name\""))
        assertEquals("St*v?[*][?][[]%_", SqliteDialect.likePattern("St%v_*?[\\%\\_"))
    }

    @Test
    fun `transactions take the write lock when they begin`() {
        assertEquals("IMMEDIATE", Sqlite.prepare(Sqlite.file(directory.resolve("a.db"))).properties["transaction_mode"])
    }

    @Test
    fun `extended constraint codes count as constraint violations`() {
        assertTrue(SqliteDialect.isConstraintViolation(SQLException("pk", null, 1555)))
        assertTrue(SqliteDialect.isConstraintViolation(SQLException("generic", null, 19)))
        assertFalse(SqliteDialect.isConstraintViolation(SQLException("busy", null, 5)))
    }

    @Test
    fun `an index statement quotes its names and needs no IF NOT EXISTS`() {
        assertEquals(
            "CREATE UNIQUE INDEX \"votes_player_site_key\" ON \"votes\" (\"player\", \"site\")",
            SqliteDialect.createIndex("votes", "votes_player_site_key", listOf("player", "site"), unique = true),
        )
        assertEquals(
            "CREATE INDEX \"votes_votedAt_idx\" ON \"votes\" (\"votedAt\")",
            SqliteDialect.createIndex("votes", "votes_votedAt_idx", listOf("votedAt"), unique = false),
        )
    }
}
