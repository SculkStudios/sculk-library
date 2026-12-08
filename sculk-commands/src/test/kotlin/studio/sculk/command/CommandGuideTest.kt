package studio.sculk.command

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.testkit.CommandTester
import studio.sculk.testkit.FakeCommandSource
import studio.sculk.text.Translations
import java.util.Locale
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** The examples on the commands page of the documentation, kept compiling and passing here. */
class CommandGuideTest {
    private val balances = mutableMapOf("Steve" to 100.0, "Alex" to 20.0)

    // guide:pay
    private val pay = command("pay") {
        description = "Send coins to another player"
        permission = "economy.pay"
        val target = word("player")
        val amount = double("amount", min = 0.01)
        player {
            val sender = source.name
            val sum = this[amount]
            if ((balances[sender] ?: 0.0) < sum) fail("<danger>You only have <balance> coins.", "balance" to balances[sender])
            balances.merge(sender, -sum, Double::plus)
            balances.merge(this[target], sum, Double::plus)
            reply("<success>Sent <amount> coins to <target>.", "amount" to sum, "target" to this[target])
        }
    }
    // end

    // guide:economy
    private val economy = command("economy", "eco") {
        permission = "economy.admin"
        help()
        literal("give", "add") {
            description = "Add coins to a balance"
            val target = word("player")
            val amount = double("amount", min = 0.01)
            executes { balances.merge(this[target], this[amount], Double::plus) }
        }
        literal("reset") {
            description = "Clear every balance"
            confirm(10.seconds)
            executes { balances.clear() }
        }
    }
    // end

    // guide:balance
    private val balance = command("balance", "bal") {
        val target = word("player").optional()
        executes {
            val name = this[target] ?: source.name
            reply("<primary><name></primary> has <value><coins></value> coins.", "name" to name, "coins" to (balances[name] ?: 0.0))
        }
    }
    // end

    // guide:daily
    private val daily = command("daily") {
        cooldown(20.hours)
        player { reply("<success>Here are your daily coins.") }
    }
    // end

    // guide:flags
    private val grant = command("grant") {
        val target = word("player")
        val silent = flag("silent", short = 's')
        val amount = flag("amount", Arguments.double(min = 0.01), short = 'n')
        executes {
            balances.merge(this[target], this[amount] ?: 100.0, Double::plus)
            if (!this[silent]) reply("<success>Granted coins to <target>.", "target" to this[target])
        }
    }
    // end

    // guide:senders
    private val home = command("home") {
        val name = word("name").optional("home")
        player { reply("<success>Going to <home>, <id>.", "home" to this[name], "id" to uniqueId) }
        console { fail("<danger>The console has no home.") }
    }
    // end

    // guide:choices
    enum class Difficulty { PEACEFUL, EASY, NORMAL, HARD }

    private val ranks = mapOf("vip" to 1, "mvp" to 2, "staff" to 3)

    private val setup = command("setup") {
        literal("difficulty") {
            val level = enum<Difficulty>("level", describe = { if (it == Difficulty.HARD) "<danger>Mobs hit hardest" else null })
            executes { reply("Difficulty: <level>", "level" to this[level]) }
        }
        literal("rank") {
            val rank = choice("rank") { source -> ranks.filterKeys { source.hasPermission("ranks.$it") } }
            executes { reply("Rank level <level>", "level" to this[rank]) }
        }
    }
    // end

    private val warps = mapOf("spawn" to "The world spawn", "shop" to "The market")

    // guide:suggestions
    private val warp = command("warp") {
        val name = word("name").describe("A warp you may use").suggests {
            warps.forEach { (warp, about) -> add(warp, "<muted><about>", "about" to about) }
        }
        player { reply("<success>Warping to <warp>.", "warp" to this[name]) }
    }
    // end

    // guide:middle
    private val send = command("send") {
        val target = word("player").optional { source.name }
        val item = word("item")
        executes { reply("Sent <item> to <target>.", "item" to this[item], "target" to this[target]) }
    }
    // end

    // guide:limits
    private val report = command("report") {
        val target = word("player")
        cooldown(5.minutes, target, bypass = "report.bypass")
        rateLimit(3, 1.hours)
        greedy("reason").also { executes { reply("<success>Reported <target>.", "target" to this[target]) } }
    }
    // end

    // guide:errors
    private val ledger = command("ledger") {
        onError<IllegalStateException> { error -> reply("<danger>The ledger is offline: <why>", "why" to error.message) }
        executes { error("the database is not reachable") }
    }
    // end

    @Test
    fun `a body per kind of sender answers each in turn`() = runTest {
        val tester = CommandTester(home)
        tester.run(FakeCommandSource("Steve"), "home base").repliesWith("Going to base")
        tester.run(FakeCommandSource.console(), "home").fails("The console has no home.")
    }

    @Test
    fun `enum and per-sender choices read as their values`() = runTest {
        val tester = CommandTester(setup)
        val steve = FakeCommandSource("Steve", permissions = setOf("ranks.vip"))
        tester.run(steve, "setup difficulty hard").replies("Difficulty: HARD")
        tester.run(steve, "setup rank vip").replies("Rank level 1")
        tester.run(steve, "setup rank staff").endsAs(CommandResult.InvalidArgument::class)
        tester.suggest(steve, "setup difficulty h").exactly("hard").withTooltip("hard", "Mobs hit hardest")
        tester.suggest(steve, "setup rank ").exactly("vip")
    }

    @Test
    fun `the guide's tester checks replies, failures and suggestions`() = runTest {
        // guide:tester
        val tester = CommandTester(pay, warp)
        val steve = FakeCommandSource("Steve", permissions = setOf("economy.pay"))

        tester.run(steve, "pay Alex 25").succeeds().replies("Sent 25.0 coins to Alex.")
        tester.run(steve, "pay Alex 1000").fails("You only have 75.0 coins.")
        tester.run(steve, "pay Alex lots").endsAs(CommandResult.InvalidArgument::class)
        tester.suggest(steve, "warp s").exactly("shop", "spawn").withTooltip("spawn", "The world spawn")
        // end
    }

    @Test
    fun `an optional argument in the middle takes its default from the run`() = runTest {
        val tester = CommandTester(send)
        tester.run(FakeCommandSource("Steve"), "send diamond").replies("Sent diamond to Steve.")
        tester.run(FakeCommandSource("Steve"), "send Alex diamond").replies("Sent diamond to Alex.")
    }

    @Test
    fun `a cooldown keyed by target still lets the sender report someone else`() = runTest {
        val tester = CommandTester(report)
        val steve = FakeCommandSource("Steve")
        tester.run(steve, "report Alex spam").succeeds()
        tester.run(steve, "report Alex spam again").repliesWith("You can use this again in")
        tester.run(steve, "report Notch spam").succeeds()
        tester.run(FakeCommandSource("Mod", permissions = setOf("report.bypass")), "report Alex spam").succeeds()
    }

    @Test
    fun `an error handler answers instead of the generic message`() = runTest {
        CommandTester(ledger).run(FakeCommandSource("Steve"), "ledger").replies("The ledger is offline: the database is not reachable")
    }

    @Test
    fun `translated messages answer in the sender's language`() = runTest {
        // guide:translated
        val translations = Translations.of(
            Locale.ENGLISH,
            mapOf(Locale.GERMAN to mapOf("sculk.command.unknown-command" to "<danger>Unbekannter Befehl.")),
        )
        val messages = CommandMessages.translated(translations)
        // end
        val tester = CommandTester(pay, messages = messages)
        tester.run(FakeCommandSource("Jonas", locale = Locale.GERMAN), "nothing").replies("Unbekannter Befehl.")
    }

    @Test
    fun `flags are optional and may come in any order`() = runTest {
        val dispatcher = CommandDispatcher().apply { register(grant) }
        val console = FakeCommandSource.console()
        dispatcher.execute(console, "grant Alex -s --amount 5")
        dispatcher.execute(console, "grant Alex")
        assertEquals(125.0, balances["Alex"])
        assertEquals(listOf("Granted coins to Alex."), console.plainMessages)
    }

    @Test
    fun `the guide's commands behave as the page says`() = runTest {
        // guide:dispatch
        val dispatcher = CommandDispatcher()
        dispatcher.register(pay)
        dispatcher.register(balance)
        val steve = FakeCommandSource("Steve", permissions = setOf("economy.pay"))

        dispatcher.execute(steve, "pay Alex 25")
        dispatcher.execute(steve, "balance Alex")

        assertEquals(listOf("Sent 25.0 coins to Alex.", "Alex has 45.0 coins."), steve.plainMessages)
        // end
    }

    @Test
    fun `the admin command lists its forms`() = runTest {
        val dispatcher = CommandDispatcher().apply { register(economy) }
        val console = FakeCommandSource.console()
        dispatcher.execute(console, "eco help")
        assertEquals(
            listOf(
                "/economy · page 1 of 1",
                "/economy help [page] · Shows how to use this command",
                "/economy give <player> <amount> · Add coins to a balance",
                "/economy reset · Clear every balance",
            ),
            console.plainMessages,
        )
    }

    @Test
    fun `the daily command runs once per cooldown`() = runTest {
        val dispatcher = CommandDispatcher().apply { register(daily) }
        val steve = FakeCommandSource("Steve")
        dispatcher.execute(steve, "daily")
        dispatcher.execute(steve, "daily")
        assertEquals("Here are your daily coins.", steve.plainMessages.first())
        assertEquals(true, steve.plainMessages.last().startsWith("You can use this again in"))
    }
}
