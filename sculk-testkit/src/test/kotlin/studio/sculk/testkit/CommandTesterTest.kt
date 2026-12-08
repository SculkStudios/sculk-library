package studio.sculk.testkit

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.command.CommandResult
import studio.sculk.command.command
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

class CommandTesterTest {
    private val pay = command("pay") {
        permission = "eco.pay"
        val target = word("player").suggests("Alex", "Steve")
        val amount = integer("amount", min = 1)
        cooldown(1.minutes)
        player {
            if (this[target] == source.name) fail("<danger>You cannot pay yourself.")
            reply("<success>Sent <amount> to <target>.", "amount" to this[amount], "target" to this[target])
        }
    }
    private val steve = FakeCommandSource("Steve", permissions = setOf("eco.pay"))
    private val commands = CommandTester(pay)

    @Test
    fun `checks chain on one run and see only the messages that run sent`() = runTest {
        commands.run(steve, "pay Alex 5").succeeds().replies("Sent 5 to Alex.")
        commands.run(steve, "pay Alex 5").succeeds().repliesWith("You can use this again in 1m")
        commands.clock.advance(1.minutes)
        commands.run(steve, "pay Steve 5").fails("You cannot pay yourself.")
        commands.run(steve, "pay Alex none").endsAs(CommandResult.InvalidArgument::class)
        commands.suggest(steve, "pay ").exactly("Alex", "Steve").excludes("Notch")
    }

    @Test
    fun `a check that does not hold says what the run did`() = runTest {
        val failure = assertThrows<AssertionError> { commands.run(FakeCommandSource.console(), "pay Alex 5").succeeds() }
        assertEquals(
            "Expected /pay Alex 5 to succeed, but it ended as WrongSender([PLAYER]) and replied [Only players can run this command.].",
            failure.message,
        )
    }

    @Test
    fun `a tree snapshot is written when missing and then guards the tree`(@TempDir directory: Path) {
        val snapshot = directory.resolve("pay.tree")
        assertTreeSnapshot(pay, snapshot)
        assertEquals(
            "/pay [eco.pay]\n  <player: a word>\n    <amount: a whole number of at least 1> runs players\n",
            Files.readString(snapshot),
        )
        assertTreeSnapshot(pay, snapshot)
        assertThrows<AssertionError> { assertTreeSnapshot(command("pay") { executes {} }, snapshot) }
    }
}
