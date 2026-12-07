package studio.sculk.data.mariadb

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.Secret
import studio.sculk.data.ColumnType
import studio.sculk.getOrThrow

class MariaDbTest {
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
    fun `text compares exactly with MariaDB's no-pad binary collation`() {
        assertEquals("VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_nopad_bin", MariaDbDialect.columnType(ColumnType.TEXT, key = true))
        assertEquals("TEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_nopad_bin", MariaDbDialect.columnType(ColumnType.TEXT, key = false))
    }

    @Test
    fun `the upsert uses VALUES because MariaDB has no row alias`() {
        assertEquals(
            "INSERT INTO `t` (`id`, `a`) VALUES (?, ?) ON DUPLICATE KEY UPDATE `a` = VALUES(`a`)",
            MariaDbDialect.upsert("t", listOf("id", "a"), "id"),
        )
    }
}
