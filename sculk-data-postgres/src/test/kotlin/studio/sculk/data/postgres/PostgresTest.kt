package studio.sculk.data.postgres

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.Secret
import studio.sculk.data.ColumnType
import studio.sculk.data.DatabaseConfig
import studio.sculk.data.DatabaseEngine
import studio.sculk.data.DatabaseTls
import studio.sculk.getOrThrow
import java.nio.file.Path
import java.sql.SQLException

class PostgresTest {
    @Test
    fun `the driver class is the one the PostgreSQL driver ships`() {
        assertTrue(java.sql.Driver::class.java.isAssignableFrom(Class.forName(Postgres.driverClassName)))
    }

    @Test
    fun `a server config points at the database and batches as multi-row inserts`() {
        val config = Postgres.prepare(Postgres.server("db", "game", "sculk", Secret("p")).getOrThrow())

        assertEquals("jdbc:postgresql://db:5432/game", config.url)
        assertEquals("true", config.properties["reWriteBatchedInserts"])
        assertInstanceOf(SculkFailure.InvalidInput::class.java, Postgres.server("db", "game", "sculk", Secret("p"), port = 0))
    }

    @Test
    fun `settings naming postgresql pick this driver and its default port`() {
        val settings = DatabaseConfig(engine = DatabaseEngine.POSTGRESQL, host = "db", database = "game", password = Secret("p"))

        val config = settings.toSettings(Path.of("plugins/Game"), Postgres).getOrThrow()

        assertEquals("jdbc:postgresql://db:5432/game", config.url)
        assertEquals("p", config.password?.reveal())
        assertEquals("postgresql", config.name)
    }

    @Test
    fun `connections time out connecting and on a silent socket unless the config says otherwise`() {
        val config = Postgres.prepare(Postgres.server("db", "game", "sculk", Secret("p")).getOrThrow())

        assertEquals("10", config.properties["connectTimeout"])
        assertEquals("300", config.properties["socketTimeout"])
    }

    @Test
    fun `columns use PostgreSQL's own types`() {
        assertEquals("BOOLEAN", PostgresDialect.columnType(ColumnType.BOOLEAN, key = false))
        assertEquals("REAL", PostgresDialect.columnType(ColumnType.REAL, key = false))
        assertEquals("DOUBLE PRECISION", PostgresDialect.columnType(ColumnType.DOUBLE, key = false))
        assertEquals("TEXT", PostgresDialect.columnType(ColumnType.TEXT, key = true))
    }

    @Test
    fun `the upsert updates in place on a key conflict`() {
        assertEquals(
            "INSERT INTO \"t\" (\"id\", \"a\") VALUES (?, ?) ON CONFLICT (\"id\") DO UPDATE SET \"a\" = excluded.\"a\"",
            PostgresDialect.upsert("t", listOf("id", "a"), "id"),
        )
        assertTrue(PostgresDialect.isConstraintViolation(SQLException("dup", "23505")))
    }

    @Test
    fun `generated keys are serial columns that come back through RETURNING`() {
        assertEquals("BIGSERIAL PRIMARY KEY", PostgresDialect.generatedKey(ColumnType.BIGINT))
        assertEquals("SERIAL PRIMARY KEY", PostgresDialect.generatedKey(ColumnType.INTEGER))
        assertEquals("RETURNING \"id\"", PostgresDialect.returning("id"))
        assertEquals("OFFSET ?", PostgresDialect.limit(limit = false, offset = true))
    }

    @Test
    fun `an update returns its rows through RETURNING with every column quoted`() {
        assertEquals("RETURNING \"id\", \"order\"", PostgresDialect.updateReturning(listOf("id", "order")))
    }

    @Test
    fun `text orders by code point and nulls sort as on the other engines`() {
        assertEquals("\"n\" COLLATE \"C\"", PostgresDialect.ordered("\"n\"", ColumnType.TEXT))
        assertEquals("\"n\"", PostgresDialect.ordered("\"n\"", ColumnType.INTEGER))
        assertEquals("\"n\" ASC NULLS FIRST", PostgresDialect.order("\"n\"", descending = false))
        assertEquals("\"n\" DESC NULLS LAST", PostgresDialect.order("\"n\"", descending = true))
    }

    @Test
    fun `an index statement quotes its names and needs no IF NOT EXISTS`() {
        assertEquals(
            "CREATE UNIQUE INDEX \"votes_player_site_key\" ON \"votes\" (\"player\", \"site\")",
            PostgresDialect.createIndex("votes", "votes_player_site_key", listOf("player", "site"), unique = true),
        )
        assertEquals(
            "CREATE INDEX \"votes_votedAt_idx\" ON \"votes\" (\"votedAt\")",
            PostgresDialect.createIndex("votes", "votes_votedAt_idx", listOf("votedAt"), unique = false),
        )
    }

    @Test
    fun `an added column's default is a literal a schema change takes, and text with a backslash is filled instead`() {
        assertEquals("0", PostgresDialect.columnDefault(ColumnType.BIGINT, key = false, 0L))
        assertEquals("TRUE", PostgresDialect.columnDefault(ColumnType.BOOLEAN, key = false, true))
        assertEquals("1.0E10", PostgresDialect.columnDefault(ColumnType.DOUBLE, key = false, 1.0e10))
        assertEquals("'Voter''s pick'", PostgresDialect.columnDefault(ColumnType.TEXT, key = false, "Voter's pick"))
        assertEquals(null, PostgresDialect.columnDefault(ColumnType.TEXT, key = false, "a\\b"))
        assertEquals(null, PostgresDialect.columnDefault(ColumnType.TEXT, key = false, "line\nbreak"))
        assertEquals(null, PostgresDialect.columnDefault(ColumnType.REAL, key = false, Float.POSITIVE_INFINITY))
    }

    @Test
    fun `a default is set in place on an existing column without touching its type or rows`() {
        assertEquals(
            """ALTER TABLE "players" ALTER COLUMN "tag" SET DEFAULT 'new'""",
            PostgresDialect.setDefault("players", "tag", ColumnType.TEXT, key = false, "new"),
        )
        assertEquals(null, PostgresDialect.setDefault("players", "tag", ColumnType.TEXT, key = false, "a\\b"))
    }

    @Test
    fun `each tls choice sets the PostgreSQL driver's own sslmode and the default leaves the driver's`() {
        val expected = mapOf(
            DatabaseTls.DEFAULT to null,
            DatabaseTls.DISABLED to "disable",
            DatabaseTls.PREFERRED to "prefer",
            DatabaseTls.REQUIRED to "require",
            DatabaseTls.VERIFY_CA to "verify-ca",
            DatabaseTls.VERIFY_FULL to "verify-full",
        )
        for ((tls, mode) in expected) {
            val config = DatabaseConfig(engine = DatabaseEngine.POSTGRESQL, host = "db", database = "game", tls = tls)

            val settings = Postgres.prepare(config.toSettings(Path.of("plugins/Game"), Postgres).getOrThrow())

            assertEquals(mode, settings.properties["sslmode"], tls.name)
        }
    }
}
