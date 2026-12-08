package studio.sculk.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.getOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class DatabaseSettingsTest {
    private val driver = object : DatabaseDriver {
        override val dialect: Dialect get() = AnsiDialect
        override val driverClassName: String get() = "none"
        override val library: String get() = "none"
    }

    @Test
    fun `the printed config never shows the password or the URL's credentials`() {
        val config = DatabaseSettings(
            driver,
            "jdbc:mysql://root:hunter2@db:3306/game?password=hunter2",
            username = "root",
            password = Secret("hunter2"),
            properties = mapOf("sslKey" to "hunter2"),
        )

        val printed = config.toString()

        assertFalse("hunter2" in printed, printed)
        assertEquals(true, "jdbc:mysql://db:3306/game" in printed)
    }

    @Test
    fun `values HikariCP would refuse are refused when the config is built`() {
        assertThrows<IllegalArgumentException> { DatabaseSettings(driver, "mysql://db/game") }
        assertThrows<IllegalArgumentException> { DatabaseSettings(driver, "jdbc:x", maximumPoolSize = 0) }
        assertThrows<IllegalArgumentException> { DatabaseSettings(driver, "jdbc:x", connectionTimeout = 100.milliseconds) }
        assertThrows<IllegalArgumentException> { DatabaseSettings(driver, "jdbc:x").with { maximumPoolSize = 0 } }
    }

    @Test
    fun `with changes only what its block sets`() {
        val base = DatabaseSettings(driver, "jdbc:x", username = "steve", maximumPoolSize = 4)
        val changed = base.with { queryTimeout = 7.seconds }
        assertEquals(7.seconds, changed.queryTimeout)
        assertEquals("steve", changed.username)
        assertEquals(4, changed.maximumPoolSize)
        assertEquals(1.minutes, base.queryTimeout)
    }

    @Test
    fun `server addresses are checked so a setting cannot add driver options to the URL`() {
        assertEquals("jdbc:mysql://db.example:3306/game", DriverSupport.server("mysql", "MySQL", "db.example", 3306, "game").getOrNull())
        assertEquals("jdbc:mysql://[::1]:3306/game", DriverSupport.server("mysql", "MySQL", "[::1]", 3306, "game").getOrNull())

        val sneaky: SculkResult<String> = DriverSupport.server("mysql", "MySQL", "db", 3306, "game?allowLoadLocalInfile=true")
        assertEquals("MySQL database", assertInstanceOf(SculkFailure.InvalidInput::class.java, sneaky).location)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, DriverSupport.server("mysql", "MySQL", "db/evil", 3306, "game"))
        assertInstanceOf(SculkFailure.InvalidInput::class.java, DriverSupport.server("mysql", "MySQL", "db", 70000, "game"))
    }
}
