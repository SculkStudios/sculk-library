package studio.sculk.command

import kotlinx.coroutines.test.runTest
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.testkit.FakeCommandSource

class ChoiceArgumentTest {
    private enum class Weather { CLEAR, RAIN, THUNDER_STORM }

    private val steve = FakeCommandSource("Steve")
    private val plain = PlainTextComponentSerializer.plainText()

    private fun lobbyOnly(worlds: Map<String, Int>) = worlds.filterKeys { it == "lobby" }

    @Test
    fun `an enum reads its lower-case names in any case and suggests them with their descriptions`() = runTest {
        val seen = mutableListOf<Weather>()
        val dispatcher = CommandDispatcher().apply {
            register(
                command("weather") {
                    val weather = enum<Weather>("weather", describe = { if (it == Weather.RAIN) "<muted>Wet" else null })
                    executes { seen += this[weather] }
                },
            )
        }
        dispatcher.execute(steve, "weather THUNDER_STORM")
        dispatcher.execute(steve, "weather rain")
        assertEquals(listOf(Weather.THUNDER_STORM, Weather.RAIN), seen)
        val offered = dispatcher.suggestions(steve, "weather r")
        assertEquals(listOf("rain"), offered.map { it.text })
        assertEquals("Wet", plain.serialize(offered.single().tooltip ?: error("no tooltip")))
        assertTrue(dispatcher.execute(steve, "weather snow") is CommandResult.InvalidArgument)
    }

    @Test
    fun `an enum can name its constants itself, and two that display alike are a wiring bug`() = runTest {
        val dispatcher = CommandDispatcher().apply {
            register(
                command("weather") {
                    val weather = enum<Weather>("weather", ignoreCase = false, display = { it.name.lowercase().replace("_", "-") })
                    executes { reply("<value>", "value" to this[weather].name) }
                },
            )
        }
        dispatcher.execute(steve, "weather thunder-storm")
        assertEquals(listOf("THUNDER_STORM"), steve.plainMessages)
        assertTrue(dispatcher.execute(steve, "weather Thunder-storm") is CommandResult.InvalidArgument)
        assertThrows<IllegalArgumentException> { Arguments.enum(Weather.entries, display = { "same" }) }
    }

    @Test
    fun `a dynamic choice offers and accepts only what it gives the sender at that moment`() = runTest {
        val worlds = mutableMapOf("lobby" to 0, "survival" to 1)
        val dispatcher = CommandDispatcher().apply {
            register(
                command("visit") {
                    val world = choice("world") { source -> if (source.hasPermission("visit.all")) worlds else lobbyOnly(worlds) }
                    executes { reply("<value>", "value" to this[world]) }
                },
            )
        }
        assertEquals(listOf("lobby"), dispatcher.suggest(steve, "visit "))
        val refused = dispatcher.execute(steve, "visit survival") as CommandResult.InvalidArgument
        assertEquals("one of lobby", refused.expected)
        steve.grant("visit.all")
        worlds["creative"] = 2
        assertEquals(listOf("creative", "lobby", "survival"), dispatcher.suggest(steve, "visit "))
        assertEquals(CommandResult.Success, dispatcher.execute(steve, "visit SURVIVAL"))
        assertEquals(listOf("1"), steve.plainMessages.takeLast(1))
    }
}
