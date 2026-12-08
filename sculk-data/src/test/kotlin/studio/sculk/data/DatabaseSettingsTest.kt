package studio.sculk.data

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.Secret
import studio.sculk.config.InvalidConfig
import studio.sculk.config.SculkConfig
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.getOrThrow
import studio.sculk.map
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class DatabaseSettingsTest {
    @TempDir
    lateinit var folder: Path

    @Serializable
    data class PluginConfig(val database: DatabaseSettings = DatabaseSettings())

    /** Stands in for a server driver module, which sculk-data's tests do not depend on. */
    private object Server : DatabaseDriver by Sqlite {
        override val engine: DatabaseEngine get() = DatabaseEngine.MARIADB

        override fun configure(settings: DatabaseSettings, dataFolder: Path) =
            DriverSupport.server("mariadb", "MariaDB", settings.host, settings.port ?: 3306, settings.database).map { url ->
                DatabaseConfig(this, url, settings.username, settings.password)
            }
    }

    @Test
    fun `a generated file holds the defaults and reads back as SQLite in the data folder`() {
        val file = folder.resolve("config.yml")

        val settings = SculkConfig.load<PluginConfig>(file).getOrThrow().value.database
        val config = settings.toConfig(folder, Sqlite).getOrThrow()

        assertTrue(file.readText().contains("connection-timeout: 30s"), file.readText())
        assertEquals("jdbc:sqlite:${folder.toAbsolutePath().normalize().resolve("data.db")}", config.url)
        assertEquals("sqlite", config.name)
    }

    @Test
    fun `a server section maps to its driver's config with the pool applied and the password kept secret`() {
        val file = folder.resolve("config.yml")
        file.writeText(
            """
            database:
              engine: mariadb
              host: db.internal
              database: lobby
              username: lobby
              password: hunter2
              pool:
                size: 4
                connection-timeout: 5s
                query-timeout: 2m
            """.trimIndent(),
        )

        val settings = SculkConfig.load<PluginConfig>(file).getOrThrow().value.database
        val config = settings.toConfig(folder, Sqlite, Server, name = "lobby").getOrThrow()

        assertEquals("jdbc:mariadb://db.internal:3306/lobby", config.url)
        assertEquals(Secret("hunter2").reveal(), config.password?.reveal())
        assertEquals(4, config.maximumPoolSize)
        assertEquals(5.seconds, config.connectionTimeout)
        assertEquals(2.minutes, config.queryTimeout)
        assertEquals("lobby", config.name)
        assertFalse("hunter2" in settings.toString())
        assertFalse("hunter2" in config.toString())
    }

    @Test
    fun `a password that fails to read is never echoed in the error`() {
        val file = folder.resolve("config.yml")
        file.writeText("database:\n  password:\n    - hunter2\n")

        val failure = SculkConfig.load<PluginConfig>(file) as InvalidConfig

        assertFalse("hunter2" in failure.describe(), failure.describe())
    }

    @Test
    fun `an engine the plugin ships no driver for is a missing integration, not a crash`() {
        val outcome = DatabaseSettings(engine = DatabaseEngine.POSTGRESQL).toConfig(folder, Sqlite)

        assertInstanceOf(SculkFailure.MissingIntegration::class.java, outcome)
    }

    @Test
    fun `a file outside the data folder is refused`() {
        listOf("../other/data.db", folder.resolveSibling("elsewhere.db").toAbsolutePath().toString(), "", ".", "a/../..").forEach { path ->
            val outcome = DatabaseSettings(file = path).toConfig(folder, Sqlite)
            assertInstanceOf(SculkFailure.InvalidInput::class.java, outcome, path)
        }
        DatabaseSettings(file = "data/players.db").toConfig(folder, Sqlite).getOrThrow()
    }

    @Test
    fun `pool values the pool refuses are invalid input naming the section`() {
        val outcome = DatabaseSettings(engine = DatabaseEngine.MARIADB, pool = PoolSettings(size = 0)).toConfig(folder, Server)

        val invalid = assertInstanceOf(SculkFailure.InvalidInput::class.java, outcome)
        assertEquals("database.pool", invalid.location)
    }

    @Test
    fun `a bad host from the file is invalid input`() {
        val outcome = DatabaseSettings(engine = DatabaseEngine.MARIADB, host = "db; DROP").toConfig(folder, Server)

        assertInstanceOf(SculkFailure.InvalidInput::class.java, outcome)
    }
}
