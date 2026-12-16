package studio.sculk.data.mysql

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

class MySqlTest {
    @Test
    fun `the driver class is the one Connector J ships`() {
        assertTrue(java.sql.Driver::class.java.isAssignableFrom(Class.forName(MySql.driverClassName)))
    }

    @Test
    fun `a server config points at the database and keeps the password secret`() {
        val config = MySql.server("db.example", "game", "sculk", Secret("hunter2"), port = 3307).getOrThrow()

        assertEquals("jdbc:mysql://db.example:3307/game", config.url)
        assertEquals("hunter2", config.password?.reveal())
        assertInstanceOf(SculkFailure.InvalidInput::class.java, MySql.server("db", "game?x=1", "sculk", Secret("p")))
    }

    @Test
    fun `prepared statements are cached unless the config says otherwise`() {
        val config = MySql.prepare(MySql.server("db", "game", "sculk", Secret("p")).getOrThrow())

        assertEquals("true", config.properties["cachePrepStmts"])
    }

    @Test
    fun `connections time out connecting and on a silent socket unless the config says otherwise`() {
        val defaults = MySql.prepare(MySql.server("db", "game", "sculk", Secret("p")).getOrThrow())
        val chosen = MySql.prepare(
            MySql.server("db", "game", "sculk", Secret("p")).getOrThrow().with { properties = mapOf("socketTimeout" to "1") },
        )

        assertEquals("10000", defaults.properties["connectTimeout"])
        assertEquals("300000", defaults.properties["socketTimeout"])
        assertEquals("1", chosen.properties["socketTimeout"])
    }

    @Test
    fun `text compares exactly and a text key has a bounded type InnoDB can index`() {
        assertEquals("VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin", MySqlDialect.columnType(ColumnType.TEXT, key = true))
        assertEquals("TEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin", MySqlDialect.columnType(ColumnType.TEXT, key = false))
        assertEquals("BOOLEAN", MySqlDialect.columnType(ColumnType.BOOLEAN, key = false))
        assertEquals("FLOAT", MySqlDialect.columnType(ColumnType.REAL, key = false))
    }

    @Test
    fun `the upsert uses the row alias rather than the deprecated VALUES function`() {
        assertEquals(
            "INSERT INTO `t` (`id`, `a`) VALUES (?, ?) AS incoming ON DUPLICATE KEY UPDATE " +
                "`id` = IF(`t`.`id` = incoming.`id`, `t`.`id`, (SELECT 1 UNION ALL SELECT 2)), `a` = incoming.`a`",
            MySqlDialect.upsert("t", listOf("id", "a"), "id"),
        )
        assertEquals(
            "INSERT INTO `t` (`id`) VALUES (?) AS incoming ON DUPLICATE KEY UPDATE `id` = incoming.`id`",
            MySqlDialect.upsert("t", listOf("id"), "id"),
        )
    }

    @Test
    fun `generated keys are AUTO_INCREMENT and read through getGeneratedKeys`() {
        assertEquals("BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY", MySqlDialect.generatedKey(ColumnType.BIGINT))
        assertEquals(null, MySqlDialect.returning("id"))
        assertEquals(false, MySqlDialect.transactionalDdl)
    }

    @Test
    fun `an update has no RETURNING, so it is read back under row locks`() {
        assertEquals(null, MySqlDialect.updateReturning(listOf("id", "votes")))
        assertEquals("FOR UPDATE", MySqlDialect.forUpdate)
    }

    @Test
    fun `an offset without a limit uses MySQL's no-limit form`() {
        assertEquals("LIMIT 18446744073709551615 OFFSET ?", MySqlDialect.limit(limit = false, offset = true))
        assertEquals("`name` LIKE ?", MySqlDialect.like("`name`"))
    }

    @Test
    fun `identifiers are quoted with backticks`() {
        assertEquals("`order`", MySqlDialect.quote("order"))
        assertTrue(MySqlDialect.isConstraintViolation(SQLException("dup", "23000", 1062)))
    }

    @Test
    fun `an index statement quotes its names and needs no IF NOT EXISTS`() {
        assertEquals(
            "CREATE UNIQUE INDEX `votes_player_site_key` ON `votes` (`player`, `site`)",
            MySqlDialect.createIndex("votes", "votes_player_site_key", listOf("player", "site"), unique = true),
        )
        assertEquals(
            "CREATE INDEX `votes_votedAt_idx` ON `votes` (`votedAt`)",
            MySqlDialect.createIndex("votes", "votes_votedAt_idx", listOf("votedAt"), unique = false),
        )
    }

    @Test
    fun `a text column is bounded for an index by modifying it in place`() {
        assertEquals(
            "ALTER TABLE `votes` MODIFY COLUMN `site` VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL",
            MySqlDialect.modifyColumn("votes", "site", MySqlDialect.columnType(ColumnType.TEXT, key = true) + " NOT NULL"),
        )
    }

    @Test
    fun `a column's default is a literal, and on unbounded TEXT the expression form MySQL requires there`() {
        assertEquals("0", MySqlDialect.columnDefault(ColumnType.BIGINT, key = false, 0L))
        assertEquals("TRUE", MySqlDialect.columnDefault(ColumnType.BOOLEAN, key = false, true))
        assertEquals("0.10000000149011612", MySqlDialect.columnDefault(ColumnType.REAL, key = false, 0.1f))
        assertEquals("'it''s'", MySqlDialect.columnDefault(ColumnType.TEXT, key = true, "it's"))
        assertEquals("('it''s')", MySqlDialect.columnDefault(ColumnType.TEXT, key = false, "it's"))
        assertEquals(null, MySqlDialect.columnDefault(ColumnType.TEXT, key = false, "a\\b"))
        assertEquals(null, MySqlDialect.columnDefault(ColumnType.TEXT, key = true, "a\\b"))
        assertEquals(null, MySqlDialect.columnDefault(ColumnType.DOUBLE, key = false, Double.NaN))
    }

    @Test
    fun `a default is set in place in its literal form, and not at all on unbounded TEXT, which stays nullable instead`() {
        assertEquals(
            "ALTER TABLE `players` ALTER COLUMN `rewarded` SET DEFAULT FALSE",
            MySqlDialect.setDefault("players", "rewarded", ColumnType.BOOLEAN, key = false, false),
        )
        assertEquals(
            "ALTER TABLE `players` ALTER COLUMN `code` SET DEFAULT 'none'",
            MySqlDialect.setDefault("players", "code", ColumnType.TEXT, key = true, "none"),
        )
        assertEquals(null, MySqlDialect.setDefault("players", "tag", ColumnType.TEXT, key = false, "new"))
    }

    @Test
    fun `each tls choice sets Connector J's own sslMode and the default leaves the driver's`() {
        val expected = mapOf(
            DatabaseTls.DEFAULT to null,
            DatabaseTls.DISABLED to "DISABLED",
            DatabaseTls.PREFERRED to "PREFERRED",
            DatabaseTls.REQUIRED to "REQUIRED",
            DatabaseTls.VERIFY_CA to "VERIFY_CA",
            DatabaseTls.VERIFY_FULL to "VERIFY_IDENTITY",
        )
        for ((tls, mode) in expected) {
            val config = DatabaseConfig(engine = DatabaseEngine.MYSQL, host = "db", database = "game", tls = tls)

            val settings = MySql.prepare(config.toSettings(Path.of("plugins/Game"), MySql).getOrThrow())

            assertEquals(mode, settings.properties["sslMode"], tls.name)
        }
    }
}
