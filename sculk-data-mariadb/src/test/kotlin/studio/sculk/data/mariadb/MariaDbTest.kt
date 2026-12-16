package studio.sculk.data.mariadb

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

class MariaDbTest {
    @Test
    fun `a snapshot write conflict is retryable without treating every general error as a conflict`() {
        assertTrue(MariaDbDialect.isConflict(java.sql.SQLException("Record has changed since last read", "HY000", 1020)))
        assertEquals(false, MariaDbDialect.isConflict(java.sql.SQLException("Other error", "HY000", 1021)))
    }

    @Test
    fun `the driver class is the one MariaDB Connector J ships`() {
        assertTrue(java.sql.Driver::class.java.isAssignableFrom(Class.forName(MariaDb.driverClassName)))
    }

    @Test
    fun `a server config points at the database`() {
        assertEquals("jdbc:mariadb://db:3306/game", MariaDb.server("db", "game", "sculk", Secret("p")).getOrThrow().url)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, MariaDb.server("db?x", "game", "sculk", Secret("p")))
    }

    @Test
    fun `connections time out connecting and on a silent socket unless the config says otherwise`() {
        val config = MariaDb.prepare(MariaDb.server("db", "game", "sculk", Secret("p")).getOrThrow())

        assertEquals("10000", config.properties["connectTimeout"])
        assertEquals("300000", config.properties["socketTimeout"])
    }

    @Test
    fun `text compares exactly with MariaDB's no-pad binary collation`() {
        assertEquals("VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_nopad_bin", MariaDbDialect.columnType(ColumnType.TEXT, key = true))
        assertEquals("TEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_nopad_bin", MariaDbDialect.columnType(ColumnType.TEXT, key = false))
    }

    @Test
    fun `the upsert uses VALUES because MariaDB has no row alias`() {
        assertEquals(
            "INSERT INTO `t` (`id`, `a`) VALUES (?, ?) ON DUPLICATE KEY UPDATE " +
                "`id` = IF(`t`.`id` = VALUES(`id`), `t`.`id`, (SELECT 1 UNION ALL SELECT 2)), `a` = VALUES(`a`)",
            MariaDbDialect.upsert("t", listOf("id", "a"), "id"),
        )
    }

    @Test
    fun `generated keys are AUTO_INCREMENT and come back through RETURNING`() {
        assertEquals("INT NOT NULL AUTO_INCREMENT PRIMARY KEY", MariaDbDialect.generatedKey(ColumnType.INTEGER))
        assertEquals("RETURNING `id`", MariaDbDialect.returning("id"))
        assertEquals("LIMIT 18446744073709551615 OFFSET ?", MariaDbDialect.limit(limit = false, offset = true))
    }

    @Test
    fun `an update has no RETURNING before MariaDB 13, so it is read back under row locks`() {
        assertEquals(null, MariaDbDialect.updateReturning(listOf("id", "votes")))
        assertEquals("FOR UPDATE", MariaDbDialect.forUpdate)
    }

    @Test
    fun `an index statement quotes its names and needs no IF NOT EXISTS`() {
        assertEquals(
            "CREATE UNIQUE INDEX `votes_player_site_key` ON `votes` (`player`, `site`)",
            MariaDbDialect.createIndex("votes", "votes_player_site_key", listOf("player", "site"), unique = true),
        )
        assertEquals(
            "CREATE INDEX `votes_votedAt_idx` ON `votes` (`votedAt`)",
            MariaDbDialect.createIndex("votes", "votes_votedAt_idx", listOf("votedAt"), unique = false),
        )
    }

    @Test
    fun `a column's default is a literal, on unbounded TEXT too, and is set in place without restating the column`() {
        assertEquals("-7", MariaDbDialect.columnDefault(ColumnType.INTEGER, key = false, -7))
        assertEquals("FALSE", MariaDbDialect.columnDefault(ColumnType.BOOLEAN, key = false, false))
        assertEquals("'Steve'", MariaDbDialect.columnDefault(ColumnType.TEXT, key = true, "Steve"))
        assertEquals("'Steve'", MariaDbDialect.columnDefault(ColumnType.TEXT, key = false, "Steve"))
        assertEquals(null, MariaDbDialect.columnDefault(ColumnType.TEXT, key = true, "a\\b"))
        assertEquals(
            "ALTER TABLE `players` ALTER COLUMN `tag` SET DEFAULT 'new'",
            MariaDbDialect.setDefault("players", "tag", ColumnType.TEXT, key = false, "new"),
        )
        assertEquals(
            "ALTER TABLE `players` ALTER COLUMN `rewarded` SET DEFAULT FALSE",
            MariaDbDialect.setDefault("players", "rewarded", ColumnType.BOOLEAN, key = false, false),
        )
    }

    @Test
    fun `each tls choice sets MariaDB Connector J's own sslMode and the default leaves the driver's`() {
        val expected = mapOf(
            DatabaseTls.DEFAULT to null,
            DatabaseTls.DISABLED to "disable",
            DatabaseTls.PREFERRED to "allow",
            DatabaseTls.REQUIRED to "trust",
            DatabaseTls.VERIFY_CA to "verify-ca",
            DatabaseTls.VERIFY_FULL to "verify-full",
        )
        for ((tls, mode) in expected) {
            val config = DatabaseConfig(engine = DatabaseEngine.MARIADB, host = "db", database = "game", tls = tls)

            val settings = MariaDb.prepare(config.toSettings(Path.of("plugins/Game"), MariaDb).getOrThrow())

            assertEquals(mode, settings.properties["sslMode"], tls.name)
        }
    }
}
