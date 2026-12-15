package studio.sculk.config

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.Path
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class MenuSettings(val title: String = "Vote", val lines: List<String> = emptyList(), val rows: Int = 3)

/** The first rewrite of a file the plugin did not write keeps the operator's original beside it. */
@OptIn(SculkExperimental::class)
class ConfigBackupTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("menus.yml")
    private val backup get() = directory.resolve("menus.yml.v1.bak")

    // Laid out as an operator would: a flush block list, a blank line inside a section, a wrapped value.
    private val handWritten = """
        title: Vote for
          the server
        lines:
        - first

        - second
    """.trimIndent() + "\n"

    @Test
    fun `a version note survives loading saving and upgrading exactly once`() {
        val note = "# baseline for this server"
        val original = "config-version: 1 $note\ntitle: Vote\nlines: []\nrows: 3\n"
        file.writeText(original)
        val config = SculkConfig.load<MenuSettings>(file).getOrThrow()
        assertEquals(original, file.readText())
        config.save(config.value.copy(rows = 4)).getOrThrow()
        assertEquals(original.replace("rows: 3", "rows: 4"), file.readText())
        SculkConfig.load<MenuSettings>(file) { version = 2 }.getOrThrow()
        assertEquals(original.replace("rows: 3", "rows: 4").replace("version: 1", "version: 2"), file.readText())
    }

    @Test
    fun `an unversioned file is backed up before its first rewrite even at the current version`() {
        file.writeText(handWritten)

        val loaded = SculkConfig.load<MenuSettings>(file) { version = 1 }.getOrThrow()

        assertEquals(MenuSettings("Vote for the server", listOf("first", "second")), loaded.value)
        assertEquals(handWritten, backup.readText())
        assertTrue("config-version: 1" in file.readText())
    }

    @Test
    fun `a versioned file laid out by hand is backed up the first time a rewrite normalises it`() {
        val versioned = "config-version: 1\n$handWritten"
        file.writeText(versioned)

        SculkConfig.load<MenuSettings>(file) { version = 1 }.getOrThrow()

        assertEquals(versioned, backup.readText())
        assertTrue("rows: 3" in file.readText())
    }

    @Test
    fun `a file the plugin wrote is not backed up when a later version only adds a key`() {
        SculkConfig.load<MenuSettings>(file) { version = 1 }.getOrThrow()
        val written = file.readText()
        file.writeText(written.replace(Regex("(?m)^rows: 3\\n"), ""))

        SculkConfig.load<MenuSettings>(file) { version = 1 }.getOrThrow()

        assertFalse(backup.exists())
        assertEquals(written, file.readText())
    }

    @Test
    fun `a file already normalised is neither rewritten nor backed up again`() {
        file.writeText(handWritten)
        SculkConfig.load<MenuSettings>(file) { version = 1 }.getOrThrow()
        backup.deleteExisting()
        val normalised = file.readText()

        SculkConfig.load<MenuSettings>(file) { version = 1 }.getOrThrow()

        assertEquals(normalised, file.readText())
        assertFalse(backup.exists())
    }

    @Test
    fun `the plan says a hand-written file is reformatted and backed up`() {
        file.writeText("config-version: 1\n$handWritten")

        val plan = SculkConfig.plan<MenuSettings>(file) { version = 1 }.getOrThrow()

        assertTrue(plan.reformats)
        assertTrue(plan.backsUp)
        assertTrue("the original backed up to menus.yml.v1.bak" in plan.describe(), plan.describe())
        assertFalse(backup.exists())
    }
}
