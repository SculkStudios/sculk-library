package studio.sculk.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

@OptIn(SculkExperimental::class)
class ConfigPlanTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("config.yml")

    private val upgrade: ConfigOptions<Settings>.() -> Unit = {
        version = 3
        migration(from = 1) { rename("motd", "welcome-message") }
        migration(from = 2) {
            remove("legacy-flag")
            set("mode", "hard-core")
            remove("never-there")
        }
    }

    @Test
    fun `a plan lists migrations, added keys and unknown keys without writing the file`() {
        val original = "config-version: 1\nmotd: Old welcome\nlegacy-flag: true\nmax-playres: 20\nstorage:\n  type: sqlite\n"
        file.writeText(original)

        val plan = SculkConfig.plan<Settings>(file, upgrade).getOrThrow()

        assertEquals(original, file.readText())
        assertFalse(directory.resolve("config.yml.v1.bak").exists())
        assertEquals(1, plan.fromVersion)
        assertEquals(3, plan.toVersion)
        assertTrue(plan.backsUp)
        assertEquals(
            listOf(
                "rename motd -> welcome-message (migration from version 1)",
                "remove legacy-flag (migration from version 2)",
                "set mode to hard-core (migration from version 2)",
                "add max-players: 100",
                "add storage.file: data.db",
                "add worlds",
            ),
            plan.changes.map(ConfigChange::describe),
        )
        assertEquals(listOf("max-playres"), plan.unknownKeys)
        assertEquals(
            """
            config.yml would change:
              version 1 -> 3, the original backed up to config.yml.v1.bak
              rename motd -> welcome-message (migration from version 1)
              remove legacy-flag (migration from version 2)
              set mode to hard-core (migration from version 2)
              add max-players: 100
              add storage.file: data.db
              add worlds
              unknown key max-playres is kept but not read
            """.trimIndent(),
            plan.describe(),
        )
    }

    @Test
    fun `loading after a plan does what the plan said`() {
        file.writeText("config-version: 1\nmotd: Old welcome\nlegacy-flag: true\n")
        SculkConfig.plan<Settings>(file, upgrade).getOrThrow()
        val config = SculkConfig.load<Settings>(file, upgrade).getOrThrow()
        assertEquals("Old welcome", config.value.welcomeMessage)
        assertEquals(Mode.HARD_CORE, config.value.mode)
        val text = file.readText()
        assertFalse("legacy-flag" in text, text)
        assertTrue("max-players: 100" in text, text)
        assertTrue(SculkConfig.plan<Settings>(file, upgrade).getOrThrow().isEmpty)
    }

    @Test
    fun `a missing file is planned as generated and not created`() {
        val plan = SculkConfig.plan<Settings>(file).getOrThrow()
        assertNull(plan.fromVersion)
        assertFalse(file.exists())
        assertEquals("config.yml does not exist; it would be generated from the defaults at version 1.", plan.describe())
    }

    @Test
    fun `a file at the current version with every key is up to date`() {
        SculkConfig.load<Settings>(file).getOrThrow()
        val plan = SculkConfig.plan<Settings>(file).getOrThrow()
        assertTrue(plan.isEmpty)
        assertEquals("config.yml is up to date at version 1.", plan.describe())
    }

    @Test
    fun `a file's plan shows a key the operator deleted coming back, without changing the value`() {
        val config = SculkConfig.load<Settings>(file).getOrThrow()
        file.writeText(file.readText().replace(Regex("max-players: 100\n"), ""))
        val plan = config.plan().getOrThrow()
        assertEquals(listOf("add max-players: 100"), plan.changes.map(ConfigChange::describe))
        assertFalse("max-players" in file.readText())
    }

    @Test
    fun `a file without a version key is planned to gain one`() {
        val full = directory.resolve("full.yml")
        SculkConfig.load<Settings>(full).getOrThrow()
        file.writeText(full.readText().lines().filterNot { "config-version" in it }.joinToString("\n"))
        val plan = SculkConfig.plan<Settings>(file).getOrThrow()
        assertEquals(listOf("add config-version: 1"), plan.changes.map(ConfigChange::describe))
    }

    @Test
    fun `a file that would fail to load fails the plan the same way`() {
        file.writeText("max-players: lots\n")
        val failure = SculkConfig.plan<Settings>(file) as InvalidConfig
        assertEquals("max-players", failure.path)
        assertEquals("max-players: lots\n", file.readText())
    }

    @Test
    fun `keys added to an existing file carry their comments and leave the operator's alone`() {
        file.writeText("# Tuned for our server.\nmax-players: 40 # raised in May\n")
        val config = SculkConfig.load<Settings>(file).getOrThrow()
        assertEquals(40, config.value.maxPlayers)
        val text = file.readText()
        assertTrue(text.startsWith("# Tuned for our server.\nmax-players: 40 # raised in May\n"), text)
        assertTrue("# Shown to players when they join.\nwelcome-message:" in text, text)
        assertTrue("# Where player data is stored.\nstorage:" in text, text)
    }

    @Test
    fun `a rename into a section moves the key and its comment`() {
        file.writeText("config-version: 1\n# The old file name.\nsqlite-file: players.db\nstorage:\n  type: sqlite\n")
        val config = SculkConfig.load<Settings>(file) {
            version = 2
            migration(from = 1) { rename("sqlite-file", "storage.file") }
        }.getOrThrow()
        assertEquals("players.db", (config.value.storage as Storage.Sqlite).file)
        val text = file.readText()
        assertTrue("  # The old file name.\n  file: players.db" in text, text)
        assertFalse("sqlite-file" in text, text)
    }

    @Test
    fun `a rename whose target parent is not a section keeps the key where it was`() {
        file.writeText("config-version: 1\nmotd: Hello\nwelcome-message: Hi\n")
        val plan = SculkConfig.plan<Settings>(file) {
            version = 2
            migration(from = 1) { rename("motd", "welcome-message.text") }
        }.getOrThrow()
        assertTrue(plan.changes.none { it is ConfigChange.Renamed })
        assertEquals(listOf("motd"), plan.unknownKeys)
    }
}
