package studio.sculk.config

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.getOrThrow
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class Bounds(val min: Int = 0, val max: Int = 10) {
    init {
        require(min <= max) { "min to be at most max" }
    }
}

@Serializable
data class Arena(val bounds: Bounds = Bounds())

@Serializable
data class Notes(val motd: String = "hi", val footer: String? = "bye")

@Serializable
data class ClickSettings(val clickCooldown: Long = 200, val rightClick: String? = null)

@Serializable
data class Clicks(val npc: ClickSettings = ClickSettings())

@Serializable
data class Rates(val rate: Double = 0.5, val chance: Float = 0.1f)

class ConfigDecodeTest {
    @TempDir
    lateinit var directory: Path

    private val file get() = directory.resolve("config.yml")

    @Test
    fun `a value its own class rejects is reported at its key, not thrown`() {
        file.writeText("bounds:\n  min: 5\n  max: 1\n")
        val failure = SculkConfig.load<Arena>(file) as InvalidConfig
        assertEquals("bounds", failure.path)
        assertEquals(2, failure.line)
        assertEquals("min to be at most max", failure.expected)
    }

    @Test
    fun `a validation rule that throws is reported with its message as the problem, not thrown`() {
        file.writeText("max-players: 20\n")
        val failure = SculkConfig.load<Settings>(file) {
            validate { settings -> require(settings.maxPlayers > 500) { "max-players must be over 500." } }
        }
        assertTrue(failure is InvalidConfig, failure.toString())
        assertEquals(
            "config.yml: expected a configuration the plugin accepts, found a problem: max-players must be over 500.",
            (failure as InvalidConfig).message,
        )
    }

    @Test
    fun `a decimal is a finite plain number, never NaN, infinity, hex or a typed literal`() {
        listOf("NaN", ".nan", "Infinity", "-.inf", "0x1p3", "1.5d", "2f", "1e999").forEach { text ->
            file.writeText("rate: $text\n")
            val failure = SculkConfig.load<Rates>(file)
            assertTrue(failure is InvalidConfig && failure.path == "rate", "$text: $failure")
        }
        file.writeText("chance: 1e39\n")
        val tooLarge = SculkConfig.load<Rates>(file)
        assertTrue(tooLarge is InvalidConfig && tooLarge.path == "chance", "a float that overflows: $tooLarge")
        file.writeText("rate: 1_000.25\nchance: -.5e-1\n")
        val rates = SculkConfig.load<Rates>(file).getOrThrow().value
        assertEquals(1000.25, rates.rate)
        assertEquals(-0.05f, rates.chance)
    }

    @Test
    fun `defaults that break a validation rule are a wiring bug`() {
        assertThrows<IllegalStateException> {
            SculkConfig.load<Settings>(file) { validate { settings -> ensure(settings.maxPlayers > 500, "max-players", "over 500") { 0 } } }
        }
    }

    @Test
    fun `null is not text, but a nullable key reads it as null`() {
        file.writeText("motd: ~\n")
        val failure = SculkConfig.load<Notes>(file) as InvalidConfig
        assertEquals("motd", failure.path)
        assertEquals("text", failure.expected)
        assertEquals("null", failure.received)
        file.writeText("motd: hello\nfooter: null\n")
        assertNull(SculkConfig.load<Notes>(file).getOrThrow().value.footer)
    }

    @Test
    fun `a doubled dollar sign keeps a placeholder as literal text`() {
        file.writeText("welcome-message: Price \$\${AMOUNT} and \${AMOUNT}\n")
        val config = SculkConfig.load<Settings>(file) { environment = mapOf("AMOUNT" to "5")::get }.getOrThrow()
        assertEquals("Price \${AMOUNT} and 5", config.value.welcomeMessage)
        assertTrue("\$\${AMOUNT}" in file.readText(), file.readText())
    }

    @Test
    fun `a missing migration step is a version bump with nothing to move`() {
        file.writeText("config-version: 1\nmax-players: 10\n")
        val config = SculkConfig.load<Settings>(file) {
            version = 3
            migration(from = 2) { rename("motd", "welcome-message") }
        }.getOrThrow()
        assertEquals(10, config.value.maxPlayers)
        assertTrue("config-version: 3" in file.readText(), file.readText())
    }

    @Test
    fun `keys the schema does not read are reported with their line and kept`() {
        file.writeText("max-playres: 20\nstorage:\n  type: sqlite\n  fiel: x.db\nper-world: {}\n")
        val unknown = mutableListOf<Pair<String, Int?>>()
        SculkConfig.load<Settings>(file) { onUnknownKey = { path, line -> unknown += path to line } }.getOrThrow()
        assertEquals(listOf("max-playres" to 1, "per-world" to 5, "storage.fiel" to 4), unknown.sortedBy { it.first })
        assertTrue("max-playres: 20" in file.readText(), file.readText())
    }

    @Test
    fun `by default an unknown key is warned about once, with the file and line, however often the file reloads`() {
        file.writeText("max-playres: 20\n")
        val warnings = mutableListOf<String>()
        val config = SculkConfig.load<Settings>(file) { warn = { warnings += it } }.getOrThrow()
        config.reload().getOrThrow()
        assertEquals(
            listOf("config.yml: unknown key 'max-playres' (line 1) is kept but not read; did you mean 'max-players'?"),
            warnings,
        )
    }

    @Test
    fun `the warning names the key a renamed one most likely became, at its own level`() {
        file.writeText("npc:\n  click-cooldown-millis: 500\n")
        val warnings = mutableListOf<String>()
        SculkConfig.load<Clicks>(file) { warn = { warnings += it } }.getOrThrow()
        assertEquals(
            listOf("config.yml: unknown key 'npc.click-cooldown-millis' (line 2) is kept but not read; did you mean 'npc.click-cooldown'?"),
            warnings,
        )
    }

    @Test
    fun `an unknown key nothing resembles is warned about without a guess`() {
        file.writeText("colour: blue\n")
        val warnings = mutableListOf<String>()
        SculkConfig.load<Settings>(file) { warn = { warnings += it } }.getOrThrow()
        assertEquals(listOf("config.yml: unknown key 'colour' (line 1) is kept but not read; check its spelling or remove it."), warnings)
    }

    @Test
    fun `in strict mode the first unknown key fails the load with the file, key, line and nearest key, and nothing is written`() {
        val text = "max-players: 20\nmax-playres: 20\nwelcome-mesage: hi\n"
        file.writeText(text)
        val warnings = mutableListOf<String>()
        val failure = SculkConfig.load<Settings>(file) {
            strict = true
            warn = { warnings += it }
        }
        assertTrue(failure is InvalidConfig, failure.toString())
        failure as InvalidConfig
        assertEquals("config.yml", failure.file)
        assertEquals("max-playres", failure.path)
        assertEquals(2, failure.line)
        assertEquals("Did you mean 'max-players'? Rename or remove the key.", failure.hint)
        assertEquals(text, file.readText())
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `strict mode accepts a file whose every key is read`() {
        file.writeText("max-players: 20\n")
        val config = SculkConfig.load<Settings>(file) { strict = true }.getOrThrow()
        assertEquals(20, config.value.maxPlayers)
    }

    @Test
    fun `in strict mode a reload that gains an unknown key fails and keeps the last good value`() {
        file.writeText("max-players: 20\n")
        val config = SculkConfig.load<Settings>(file) { strict = true }.getOrThrow()
        file.writeText("max-players: 30\nmax-playres: 40\n")
        assertTrue(config.reload() is InvalidConfig)
        assertEquals(20, config.value.maxPlayers)
    }

    @Test
    fun `the nearest key is a typo of a few letters or the same words with one added or dropped`() {
        val known = listOf("max-players", "click-cooldown", "welcome-message", "storage")
        assertEquals("max-players", nearestKey("max-playres", known))
        assertEquals("click-cooldown", nearestKey("click-cooldown-millis", known))
        assertEquals("welcome-message", nearestKey("message", known))
        assertEquals("storage", nearestKey("storag", known))
        assertNull(nearestKey("colour", known))
        assertNull(nearestKey("players-max", known))
    }

    @Test
    fun `a syntax error names the line but never quotes it`() {
        file.writeText("storage:\n  type: mysql\n  password: hunter2 [\n  host: [unclosed\n")
        val failure = SculkConfig.load<Settings>(file) as InvalidConfig
        assertEquals("valid YAML", failure.expected)
        assertTrue(failure.line != null, failure.describe())
        assertTrue("hunter2" !in failure.describe() && "unclosed" !in failure.describe(), failure.describe())
    }

    @Test
    fun `an alias bomb is rejected before it is expanded`() {
        val bomb = buildString {
            append("a: &a [x, x, x, x, x, x, x, x, x]\n")
            ('b'..'k').forEachIndexed { index, name ->
                val previous = 'a' + index
                append(
                    "$name: &$name [*$previous, *$previous, *$previous, *$previous, *$previous, *$previous, *$previous, *$previous, *$previous]\n",
                )
            }
        }
        file.writeText(bomb)
        val failure = SculkConfig.load<Settings>(file) as InvalidConfig
        assertEquals("valid YAML", failure.expected)
    }
}
