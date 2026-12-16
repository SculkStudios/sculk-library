package studio.sculk.config

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class VoteSettings(
    val rewards: VoteRewards = VoteRewards(),
    @Comment("Voting sites by name.")
    val sites: Map<String, String> = emptyMap(),
    val database: VoteDatabase = VoteDatabase(),
)

@Serializable
data class VoteRewards(val command: String = "", val points: Int = 1)

@Serializable
data class VoteDatabase(val host: String = "127.0.0.1", val password: String = "")

/** Upgrading a file written before the plugin versioned it, as a plugin's previous major version left it. */
@OptIn(SculkExperimental::class)
class ConfigMigrationTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("config.yml")

    private val legacy = """
        # DaisyVotes settings

        # Run for every vote.
        reward-command: eco give %player% 100 # paid in coins
        reward-points: 2
        # Each site is name;url.
        sites:
          - PlanetMC;https://planet.example/vote
          - TopG;https://topg.example/vote
        storage:
          mysql:
            # The database host.
            host: db.internal
            password: ${'$'}{DB_PASSWORD}
    """.trimIndent() + "\n"

    private val fromLegacy: ConfigOptions<VoteSettings>.() -> Unit = {
        version = 1
        assumeVersion = 0
        environment = { name -> if (name == "DB_PASSWORD") "hunter2" else null }
        migration(from = 0) {
            rename("reward-command", "rewards.command")
            rename("reward-points", "rewards.points")
            transform("sites") { sites ->
                (sites as List<*>).associate { site -> (site as String).substringBefore(';') to site.substringAfter(';') }
            }
            rename("storage.mysql", "database")
        }
    }

    @Test
    fun `an invalid version never falls back to an assumed migration`() {
        var calls = 0
        val options: ConfigOptions<MenuSettings>.() -> Unit = {
            version = 2
            migration(1) {
                transform("rows") {
                    calls++
                    it
                }
            }
        }
        for (version in listOf("2x", "-1", "null", "{old: 1}", "3")) {
            val original = "rows: 2\nconfig-version: $version\n"
            file.writeText(original)
            for (result in listOf(SculkConfig.plan(file, options), SculkConfig.load(file, options))) {
                assertEquals("config-version", (result as InvalidConfig).path)
                assertEquals(2, result.line)
                assertEquals("config.yml", result.file)
                assertEquals(0, calls)
                assertEquals(original, file.readText())
            }
        }
        file.writeText("rows: 2\n")
        SculkConfig.load(file, options).getOrThrow()
        assertEquals(1, calls)
    }

    @Test
    fun `duplicate keys report the second line and path before any upgrade`() {
        for ((original, path, line) in listOf(
            Triple("rows: 2\n'rows': 3\n", "rows", 2),
            Triple("rewards:\n  points: 1\n  points: 2\n", "rewards.points", 3),
            Triple("config-version: 1\nconfig-version: 2\n", "config-version", 2),
            Triple("list:\n  - rows: 1\n    rows: 2\n", "list[0].rows", 3),
        )) {
            file.writeText(original)
            for (failure in listOf(SculkConfig.plan<VoteSettings>(file), SculkConfig.load<VoteSettings>(file))) {
                assertEquals(path, (failure as InvalidConfig).path)
                assertEquals(line, failure.line)
                assertEquals("config.yml", failure.file)
                assertEquals(original, file.readText())
            }
        }
    }

    @Test
    fun `a file without a version key runs the migration from the assumed version and keeps its comments and placeholders`() {
        file.writeText(legacy)
        val config = SculkConfig.load(file, fromLegacy).getOrThrow()
        assertEquals(
            VoteSettings(
                VoteRewards("eco give %player% 100", 2),
                mapOf("PlanetMC" to "https://planet.example/vote", "TopG" to "https://topg.example/vote"),
                VoteDatabase("db.internal", "hunter2"),
            ),
            config.value,
        )
        val text = file.readText()
        assertTrue(text.startsWith("# DaisyVotes settings\n\n"), "the file's header stays at the top: $text")
        assertTrue("rewards:\n  # Run for every vote.\n  command: eco give %player% 100 # paid in coins\n" in text, text)
        assertTrue("# Each site is name;url.\nsites:\n  PlanetMC: https://planet.example/vote\n" in text, text)
        assertTrue("  # The database host.\n  host: db.internal\n  password: \${DB_PASSWORD}\n" in text, text)
        assertFalse("storage" in text, "a section a move empties is removed, not left as {}: $text")
        assertTrue("config-version: 1" in text, text)
        assertEquals(legacy, directory.resolve("config.yml.v0.bak").readText())
    }

    @Test
    fun `the plan of an unversioned file names the assumed version, the transform and the moves without any value`() {
        file.writeText(legacy)
        val plan = SculkConfig.plan(file, fromLegacy).getOrThrow()
        assertEquals(0, plan.fromVersion)
        assertTrue(plan.versionAssumed)
        assertTrue(plan.backsUp)
        assertEquals(
            listOf(
                "rename reward-command -> rewards.command (migration from version 0)",
                "rename reward-points -> rewards.points (migration from version 0)",
                "transform sites (migration from version 0)",
                "rename storage.mysql -> database (migration from version 0)",
                "add config-version: 1",
            ),
            plan.changes.map(ConfigChange::describe),
        )
        val described = plan.describe()
        assertTrue("version 0 (assumed: the file has no config-version) -> 1, the original backed up to config.yml.v0.bak" in described)
        assertFalse("planet.example" in described || "DB_PASSWORD" in described, described)
        assertEquals(legacy, file.readText())
    }

    @Test
    fun `by default a file without a version key is at version 1 and runs the migrations from 1`() {
        file.writeText("motd: Hello\n")
        val plan = SculkConfig.plan<Settings>(file) {
            version = 2
            migration(from = 1) { rename("motd", "welcome-message") }
        }.getOrThrow()
        assertEquals(1, plan.fromVersion)
        assertTrue(plan.versionAssumed)
        assertEquals("rename motd -> welcome-message (migration from version 1)", plan.changes.first().describe())
    }

    @Test
    fun `assuming the current version treats an unversioned file as up to date and runs nothing`() {
        file.writeText("motd: Hello\n")
        val plan = SculkConfig.plan<Settings>(file) {
            version = 2
            assumeVersion = 2
            migration(from = 1) { rename("motd", "welcome-message") }
        }.getOrThrow()
        assertTrue(plan.changes.none { it is ConfigChange.Renamed })
        assertEquals(listOf("motd"), plan.unknownKeys)
    }

    @Test
    fun `an assumed version outside 0 to the current version is a programming error`() {
        file.writeText("motd: Hello\n")
        assertThrows(IllegalArgumentException::class.java) {
            SculkConfig.load<Settings>(file) { assumeVersion = 3 }
        }
        assertThrows(IllegalArgumentException::class.java) {
            SculkConfig.load<Settings>(file) { migration(from = -1) {} }
        }
    }

    @Test
    fun `a transform of a section keeps the comments of the entries that remain and may drop others`() {
        file.writeText(
            """
            config-version: 1
            database:
              # Where the database runs.
              host: db.internal # private network
              port: 3306
              password: ${'$'}{DB_PASSWORD}
            """.trimIndent() + "\n",
        )
        val config = SculkConfig.load<VoteSettings>(file) {
            version = 2
            environment = { "secret" }
            migration(from = 1) {
                transform("database") { section -> (section as Map<*, *>).filterKeys { it != "port" } }
            }
        }.getOrThrow()
        assertEquals(VoteDatabase("db.internal", "secret"), config.value.database)
        val text = file.readText()
        assertTrue("  # Where the database runs.\n  host: db.internal # private network\n  password: \${DB_PASSWORD}\n" in text, text)
        assertFalse("port" in text, text)
    }

    @Test
    fun `a transform can turn a value into another shape, and one that changes nothing is not planned`() {
        file.writeText("config-version: 1\nrewards: eco give %player% 5\n")
        val options: ConfigOptions<VoteSettings>.() -> Unit = {
            version = 2
            migration(from = 1) {
                transform("rewards") { command -> mapOf("command" to command, "points" to 5) }
                transform("sites") { it }
                transform("never-there") { error("not called") }
            }
        }
        val transformed = SculkConfig.plan(file, options).getOrThrow().changes.filterIsInstance<ConfigChange.Transformed>()
        assertEquals(listOf("transform rewards (migration from version 1)"), transformed.map(ConfigChange::describe))
        assertEquals(VoteRewards("eco give %player% 5", 5), SculkConfig.load(file, options).getOrThrow().value.rewards)
    }

    @Test
    fun `a value the transform cannot convert fails the load at that key without echoing it, and writes nothing`() {
        val original = "config-version: 1\n# Sites.\nsites: not-a-list\n"
        file.writeText(original)
        val failure = SculkConfig.load<VoteSettings>(file) {
            version = 2
            migration(from = 1) { transform("sites") { (it as List<*>).associate { site -> site to site } } }
        } as InvalidConfig
        assertEquals("sites", failure.path)
        assertEquals(3, failure.line)
        assertFalse("not-a-list" in failure.message, failure.message)
        assertEquals(original, file.readText())
        assertFalse(directory.resolve("config.yml.v1.bak").exists())
    }

    @Test
    fun `a nested key moves into another nested section and the sections it leaves empty go`() {
        file.writeText("config-version: 1\nold:\n  deep:\n    # Kept with the key.\n    host: db.internal\nother: 1\n")
        SculkConfig.load<VoteSettings>(file) {
            version = 2
            migration(from = 1) {
                rename("old.deep.host", "database.host")
                remove("other")
            }
        }.getOrThrow()
        val text = file.readText()
        assertTrue("database:\n  # Kept with the key.\n  host: db.internal\n" in text, text)
        assertFalse("old" in text || "deep" in text || "other" in text, text)
    }
}
