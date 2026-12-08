package studio.sculk.command

import kotlinx.coroutines.test.runTest
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.getOrNull
import studio.sculk.testkit.FakeCommandSource

class ArgumentTypeTest {
    @Test
    fun `a case-sensitive choice matches its words exactly and a case-insensitive one in any case`() {
        val console = FakeCommandSource.console()
        val exact = Arguments.choice(mapOf("Creative" to 1), ignoreCase = false)
        assertEquals(1, exact.parse("Creative", console).getOrNull())
        assertTrue(exact.parse("creative", console) is SculkFailure)
        val loose = Arguments.choice(mapOf("Creative" to 1))
        assertEquals(1, loose.parse("CREATIVE", console).getOrNull())
    }

    @Test
    fun `a case-sensitive choice cannot share a word with a literal beside it`() {
        assertThrows<IllegalStateException> {
            command("mode") {
                literal("reset") { executes {} }
                choice("mode", mapOf("reset" to 0, "creative" to 1), ignoreCase = false)
            }
        }
        command("mode") {
            literal("reset") { executes {} }
            choice("mode", mapOf("reset" to 0, "creative" to 1)).also { executes {} }
        }
    }

    @Test
    fun `the dispatcher explains a value the client cannot check, and leaves values it checks to the client`() = runTest {
        val dispatcher = CommandDispatcher().apply {
            register(
                command("mute") {
                    duration("length")
                    integer("strikes", min = 1).also { executes {} }
                },
            )
        }
        val console = FakeCommandSource.console()
        val explained = dispatcher.suggestions(console, "mute 5x")
        assertEquals(listOf("5x"), explained.map { it.text })
        assertEquals(
            "Invalid <length>: expected a duration such as 90s, 5m or 1h30m, found '5x'.",
            PlainTextComponentSerializer.plainText().serialize(explained.single().tooltip ?: Component.empty()),
        )
        assertEquals(emptyList<Suggestion>(), dispatcher.suggestions(console, "mute 5m x"))
        assertEquals(emptyList<Suggestion>(), dispatcher.suggestions(console, "mute 5m"))
        assertEquals(listOf("1h30d", "1h30h", "1h30m", "1h30s"), dispatcher.suggest(console, "mute 1h30"))
    }

    private val console = FakeCommandSource.console()

    private fun ArgumentType<*>.accepts(text: String): Boolean = parse(text, console) is SculkResult.Success

    @Test
    fun `a number is a finite plain decimal, as Brigadier reads one`() {
        val number = Arguments.double()
        listOf("12", "-0.5", ".5", "3.", "0").forEach { assertTrue(number.accepts(it), it) }
        listOf("NaN", "Infinity", "-Infinity", "1e3", "0x1p3", "5d", "5f", "+5", "", "-", ".", "1" + "0".repeat(400)).forEach {
            assertFalse(number.accepts(it), it)
        }
    }

    @Test
    fun `a whole number is ASCII digits with an optional minus, as Brigadier reads one`() {
        listOf(Arguments.integer(), Arguments.long()).forEach { type ->
            assertTrue(type.accepts("-42"))
            assertTrue(type.accepts("007"))
            listOf("+5", "1.0", "1e3", "0x10", "", "١٢").forEach { assertFalse(type.accepts(it), it) }
        }
    }

    @Test
    fun `a boolean is lower-case true or false, since Brigadier's boolean is case-sensitive`() {
        val bool = Arguments.boolean()
        assertTrue(bool.accepts("true"))
        assertTrue(bool.accepts("false"))
        assertFalse(bool.accepts("TRUE"))
    }

    @Test
    fun `a duration too large to represent is refused rather than read as infinite`() {
        val unbounded = Arguments.duration()
        assertTrue(unbounded.accepts("36500d"))
        assertFalse(unbounded.accepts("9223372036854775807d"))
        assertFalse(unbounded.accepts("9223372036854775807s"))
    }

    @Test
    fun `choices that differ only in case are refused when declared`() {
        val failure = assertThrows<IllegalArgumentException> { Arguments.choice(mapOf("Spam" to 1, "spam" to 2)) }
        assertEquals("Choices Spam and spam differ only in case.", failure.message)
    }

    @Test
    fun `a choice is a word a server reads unquoted, matched ignoring case`() {
        assertThrows<IllegalArgumentException> { Arguments.choice(mapOf("dark red" to 1)) }
        assertThrows<IllegalArgumentException> { Arguments.choice(mapOf("#ff0000" to 1)) }
        assertTrue(Arguments.choice(mapOf("dark_red" to 1)).accepts("DARK_RED"))
    }

    // Regression, found by fuzzing: Adventure reported a bad namespace character past the value's length by throwing
    // StringIndexOutOfBoundsException, which failed the command instead of answering the player.
    @Test
    fun `a key is refused as invalid input wherever its bad character is`() {
        val key = Arguments.key()
        assertTrue(key.accepts("minecraft:stone"))
        assertTrue(key.accepts("stone"))
        listOf("namespaceX:v", "Stone", "a:b:c", "ns:Bad", "nul\u0000:x").forEach { assertFalse(key.accepts(it), it) }
    }
}
