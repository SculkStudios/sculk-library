package studio.sculk.codegen.it

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.command.Arguments
import studio.sculk.command.CommandDispatcher
import studio.sculk.command.CommandSpec
import studio.sculk.command.SenderKind
import studio.sculk.command.command
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeCommandSource
import java.math.BigDecimal
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

class GeneratedCommandsTest {
    private fun payDsl(calls: Calls) = command("pay", "send") {
        description = "Pays a player"
        permission = "economy.pay"
        help()
        val target = word("target")
        val amount = amount("amount", min = BigDecimal("0.01"), max = BigDecimal("1000000"))
        val silent = flag("silent", short = 's', description = "Pays without telling them")
        val note = flag("note", Arguments.word())
        executes { calls.seen += "pay ${source.name} ${this[target]} ${this[amount]} ${this[silent]} ${this[note]}" }
    }

    private fun kitDsl(calls: Calls) = command("kit") {
        description = "Kits"
        executes { calls.seen += "list ${source.name}" }
        literal("give", "g") {
            description = "Gives a kit"
            permission = "kit.give"
            cooldown(5.seconds, bypass = "kit.nocooldown")
            val kit = word("kit").describe("Which kit")
            val count = integer("count", min = 1, max = 64).optional()
            executes { calls.seen += "give ${source.name} ${this[kit]} ${this[count]}" }
            player { calls.seen += "give-player ${source.name} $uniqueId ${this[kit]} ${this[count]}" }
        }
        literal("admin") {
            literal("reset") {
                permission = "kit.admin"
                val id = uuid("player-id")
                val reason = greedy("reason", maxLength = 64)
                executes { calls.seen += "reset ${this[id]} ${this[reason]}" }
            }
        }
    }

    private fun modeDsl(seen: MutableList<String>) = command("mode") {
        val mode = enum<Mode>("mode")
        val until = duration("until", max = 1.hours).optional()
        val level = long("level", min = -5L).optional()
        executes { seen += "set ${this[mode]} ${this[until]} ${this[level]}" }
    }

    private val inputs = listOf(
        "pay Alex 12.5",
        "pay Alex 1.5k --silent --note thanks",
        "send Alex 0 -s",
        "pay help",
        "pay",
        "kit",
        "kit give starter",
        "kit g starter 70",
        "kit give starter 3",
        "kit admin reset 3f1c2b4e-1111-4222-8333-944455556666 broke the rules twice",
        "kit admin reset not-a-uuid reason",
        "mode creative",
        "mode survival 30m -3",
        "mode survival 2h",
        "mode adventure",
    )

    private val senders = listOf(
        FakeCommandSource.console(),
        FakeCommandSource("Steve", SenderKind.PLAYER, setOf("economy.pay", "kit.give")),
        FakeCommandSource("Alex", SenderKind.PLAYER),
    )

    /** Every input from every sender, through one dispatcher per spec set: the results, replies and calls in order. */
    private suspend fun transcript(specs: List<CommandSpec>, calls: List<String>): List<String> {
        val dispatcher = CommandDispatcher(clock = FakeClock())
        specs.forEach(dispatcher::register)
        val lines = mutableListOf<String>()
        senders.forEach { sender ->
            inputs.forEach { input ->
                val result = dispatcher.execute(sender, input)
                lines += "${sender.name} /$input -> ${result::class.simpleName} ${result.message(dispatcher.text, dispatcher.messages)}"
            }
            lines += "suggest ${dispatcher.suggest(sender, "kit ")} ${dispatcher.suggest(sender, "mode ")}"
        }
        return lines + calls
    }

    @Test
    fun `generated commands build the same tree as the DSL declaring them`() {
        val calls = Calls()
        val generated = generatedCommands(KitCommand(calls), PayCommand(calls))
        val written = listOf(kitDsl(calls), modeDsl(mutableListOf()), payDsl(calls))
        assertEquals(written.map(CommandSpec::tree), generated.map(CommandSpec::tree))
        assertEquals(written.map { it.aliases to it.description }, generated.map { it.aliases to it.description })
        val console = FakeCommandSource.console()
        assertEquals(written.map { it.help(console) }.toString(), generated.map { it.help(console) }.toString())
    }

    @Test
    fun `generated commands answer every input as the DSL commands do and call the functions with the same values`() = runTest {
        val generatedCalls = Calls()
        ModeCommand.seen.clear()
        val generated = transcript(generatedCommands(KitCommand(generatedCalls), PayCommand(generatedCalls)), emptyList()) +
            generatedCalls.seen + ModeCommand.seen
        val writtenCalls = Calls()
        val modeSeen = mutableListOf<String>()
        val written = transcript(listOf(kitDsl(writtenCalls), modeDsl(modeSeen), payDsl(writtenCalls)), emptyList()) +
            writtenCalls.seen + modeSeen
        assertEquals(written.joinToString("\n"), generated.joinToString("\n"))
        assertEquals(true, generatedCalls.seen.any { it.startsWith("give-player Steve") }, "a player sender reaches the PlayerContext function")
    }
}
