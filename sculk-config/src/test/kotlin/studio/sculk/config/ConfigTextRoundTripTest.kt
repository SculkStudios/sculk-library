package studio.sculk.config

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class Entry(val name: String = "", val lore: List<String> = listOf(""))

@Serializable
data class Holder(
    val title: String = "",
    val entries: List<Entry> = listOf(Entry()),
    val lines: List<String> = listOf("", "x"),
    val labels: Map<String, String> = mapOf("blank" to ""),
)

@Serializable
data class Nickname(val nick: String? = "Bob", val name: String = "Bob")

// The default a generated file is written from, set by the test before each load.
private var generatedDefault = ""

@Serializable
data class Generated(val text: String = generatedDefault, val lines: List<String> = listOf(generatedDefault))

/** Text written from code reads back as the same text through every path that writes a file. */
@OptIn(SculkExperimental::class)
class ConfigTextRoundTripTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("holder.yml")

    private fun holding(text: String) = Holder(text, listOf(Entry(text, listOf(text, "plain"))), listOf(text), mapOf("key" to text))

    @Test
    fun `saving a generated file's own value writes it back unchanged`() {
        val config = SculkConfig.load<Holder>(file).getOrThrow()
        val generated = file.readText()

        config.save(config.value).getOrThrow()

        assertEquals(Holder(), config.value)
        assertEquals(generated, file.readText())
        assertEquals(Holder(), SculkConfig.load<Holder>(file).getOrThrow().value)
    }

    @Test
    fun `every tricky text survives generation and a save of the generated value`() {
        TRICKY.forEachIndexed { index, text ->
            generatedDefault = text
            val path = directory.resolve("generated-$index.yml")
            val generated = SculkConfig.load<Generated>(path).getOrThrow()
            assertEquals(Generated(text, listOf(text)), generated.value, "text <$text>")
            assertEquals(Generated(text, listOf(text)), SculkConfig.load<Generated>(path).getOrThrow().value, "text <$text>")

            generated.save(generated.value).getOrThrow()

            assertEquals(Generated(text, listOf(text)), SculkConfig.load<Generated>(path).getOrThrow().value, "text <$text>")
        }
    }

    @Test
    fun `every tricky text survives a save and the next load`() {
        val config = SculkConfig.load<Holder>(file).getOrThrow()
        for (text in TRICKY) {
            config.save(holding(text)).getOrThrow()

            assertEquals(holding(text), config.value, "text <$text>")
            assertEquals(holding(text), SculkConfig.load<Holder>(file).getOrThrow().value, "text <$text> in ${file.readText()}")
        }
    }

    @Test
    fun `every tricky text survives an update and the next load`() {
        val config = SculkConfig.load<Holder>(file).getOrThrow()
        for (text in TRICKY) {
            config.update(mapOf("title" to text)).getOrThrow()

            assertEquals(text, config.value.title, "text <$text>")
            assertEquals(text, SculkConfig.load<Holder>(file).getOrThrow().value.title, "text <$text> in ${file.readText()}")
        }
    }

    @Test
    fun `an update clears a nullable text setting with null and sets any other text literally`() {
        val path = directory.resolve("nickname.yml")
        val config = SculkConfig.load<Nickname>(path).getOrThrow()

        config.update(mapOf("nick" to "null", "name" to "null")).getOrThrow()
        assertEquals(Nickname(nick = null, name = "null"), SculkConfig.load<Nickname>(path).getOrThrow().value)

        config.update(mapOf("nick" to "~x", "name" to "")).getOrThrow()
        assertEquals(Nickname(nick = "~x", name = ""), SculkConfig.load<Nickname>(path).getOrThrow().value)
    }

    @Test
    fun `every tricky text a migration transform writes survives the load and the next one`() {
        // A transform writes text as written, so a placeholder it returns reads the environment, as documented.
        for (text in TRICKY.filterNot { "\${" in it }) {
            file.writeText("config-version: 1\ntitle: old\nlines:\n- old\nentries:\n- name: old\n  lore:\n  - old\n")
            val options: ConfigOptions<Holder>.() -> Unit = {
                version = 2
                migration(from = 1) {
                    transform("title") { text }
                    transform("lines") { listOf(text) }
                    transform("entries") { listOf(mapOf("name" to text, "lore" to listOf(text, "plain"))) }
                }
            }

            val loaded = SculkConfig.load(file, Holder.serializer(), options).getOrThrow().value

            val expected = Holder(text, listOf(Entry(text, listOf(text, "plain"))), listOf(text), mapOf("blank" to ""))
            assertEquals(expected, loaded, "text <$text>")
            assertEquals(expected, SculkConfig.load(file, Holder.serializer(), options).getOrThrow().value, "text <$text>")
        }
    }

    @Test
    fun `a save keeps the comments on the items of a list it writes again`() {
        file.writeText(
            """
            title: ''
            lines:
            # the first line
            - one
            # the second line
            - two
            entries: []
            labels: {}
            """.trimIndent() + "\n",
        )
        val config = SculkConfig.load<Holder>(file).getOrThrow()

        config.save(config.value.copy(title = "changed", lines = listOf("one", "TWO"))).getOrThrow()

        val written = file.readText()
        assertTrue(Regex("# the first line\\n *- one\n").containsMatchIn(written), written)
        assertTrue(Regex("# the second line\\n *- TWO\n").containsMatchIn(written), written)
    }

    private companion object {
        val TRICKY = listOf(
            "", " ", "  ", "null", "Null", "NULL", "~", "true", "False", "yes", "No", "on", "OFF", "y", "n",
            "0", "123", "-1", "+1", "1.5", "1e3", "0x1F", "0o17", ".inf", "-.Inf", ".nan", "1_000",
            " leading", "trailing ", "# hash", "a #b", "a: b", "a:b", "- dash", "-", "?", "? q", ": c", "[x]", "{x}", "x, y",
            "'single'", "\"double\"", "it's", "*alias", "&anchor", "!tag", "%percent", "@at", "`tick", "|", ">", "<red>x",
            "multi\nline", "trailing newline\n", "tab\there", "back\\slash", "\${NOT_SET}", "$\${ESCAPED}", "ünïcödé ✓", "😀",
        )
    }
}
