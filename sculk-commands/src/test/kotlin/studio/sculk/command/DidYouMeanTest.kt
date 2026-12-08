package studio.sculk.command

import kotlinx.coroutines.test.runTest
import net.kyori.adventure.text.event.ClickEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import studio.sculk.testkit.FakeCommandSource

class DidYouMeanTest {
    private val steve = FakeCommandSource("Steve")
    private val dispatcher = CommandDispatcher().apply {
        register(
            command("warp") {
                literal("set") { word("name").also { executes {} } }
                literal("delete") {
                    permission = "warp.admin"
                    word("name").also { executes {} }
                }
            },
        )
        register(command("pay") { integer("amount", min = 1).also { executes {} } })
    }

    @Test
    fun `the nearest word is one edit away for short words and two for longer ones, swaps counting once`() {
        assertEquals("set", closestWord("sett", listOf("set", "delete")))
        assertEquals("help", closestWord("hlep", listOf("help", "home")))
        assertEquals("teleport", closestWord("telport", listOf("teleport")))
        assertEquals("teleport", closestWord("tleeport", listOf("teleport")))
        assertNull(closestWord("xyz", listOf("set", "help")))
        assertNull(closestWord("set", listOf("set", "sex")))
    }

    @Test
    fun `a misspelt word is marked where it starts and corrected with the rest of the input kept`() = runTest {
        val result = dispatcher.execute(steve, "warp sett home") as CommandResult.UnknownCommand
        assertEquals(5, result.position)
        assertEquals("warp set home", result.didYouMean)
        assertEquals(
            listOf("Unknown command. Type /help for a list.\nwarp sett home<--[HERE]\nDid you mean /warp set home?"),
            steve.plainMessages,
        )
        assertEquals(ClickEvent.suggestCommand("/warp set home"), steve.messages.single().children().last().clickEvent())
    }

    @Test
    fun `only words the sender may use are offered as corrections`() = runTest {
        val result = dispatcher.execute(steve, "warp delet home") as CommandResult.UnknownCommand
        assertNull(result.didYouMean)
        assertEquals(
            "warp delete home",
            (dispatcher.execute(FakeCommandSource.console(), "warp delet home") as CommandResult.UnknownCommand).didYouMean,
        )
    }

    @Test
    fun `a misspelt command name is corrected without a marker`() = runTest {
        val result = dispatcher.execute(steve, "wapr set home") as CommandResult.UnknownCommand
        assertEquals("warp set home", result.didYouMean)
        assertEquals(listOf("Unknown command. Type /help for a list.\nDid you mean /warp set home?"), steve.plainMessages)
    }

    @Test
    fun `a refused value is marked where it starts, with at most ten characters before it`() = runTest {
        dispatcher.execute(steve, "pay lots")
        dispatcher.execute(steve, "warp set home extra")
        assertEquals("Invalid <amount>: expected a whole number of at least 1, found 'lots'.\npay lots<--[HERE]", steve.plainMessages[0])
        assertEquals("Unknown command. Type /help for a list.\n... set home extra<--[HERE]", steve.plainMessages[1])
    }
}
