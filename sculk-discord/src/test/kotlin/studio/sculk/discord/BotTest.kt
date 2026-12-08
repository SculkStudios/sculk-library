package studio.sculk.discord

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeAnswer
import studio.sculk.testkit.FakeDiscord
import studio.sculk.testkit.FakeExecutor
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class BotTest {
    private val failures = CopyOnWriteArrayList<Throwable>()
    private val scope = SculkScope.root("plugin", FakeExecutor()) { failures += it }
    private val discord = FakeDiscord()
    private val staff = Snowflake(10)

    private suspend fun bot(): DiscordBot = DiscordBot.open(scope, discord).getOrThrow()

    private fun confirm(id: String) = ComponentsMessage(
        listOf(Container(listOf(TextDisplay("Ban them?"), ActionRow(listOf(InteractiveButton(id, "Ban", ButtonStyle.DANGER)))))),
    )

    @Test
    fun `a slash command reaches its handler with typed options and the reply is recorded`() = runTest {
        val bot = bot()
        bot.registerCommands(
            listOf(SlashCommand("balance", "Show a balance", listOf(CommandOption.User("player", "Whose", required = true)))),
        ).getOrThrow()
        bot.onCommand("balance") { interaction ->
            val who = interaction.entity("player")
            interaction.reply(
                ClassicMessage(DiscordMarkdown.render("<who> has 5 coins", "who" to who?.let(DiscordMarkdown::user))),
                ephemeral = true,
            )
        }
        val answer = discord.runCommand("balance", mapOf("player" to OptionValue.Entity(Snowflake(77)))).awaitAnswer() as FakeAnswer.Reply
        assertTrue(answer.ephemeral)
        assertEquals("<@77> has 5 coins", (answer.message as ClassicMessage).content)
        assertTrue(failures.isEmpty())
    }

    @Test
    fun `a collector receives the press of its button and handlers do not`() = runTest {
        val bot = bot()
        discord.addChannel(staff, "staff")
        val id = InteractionIds.unique("ban")
        val handled = CopyOnWriteArrayList<String>()
        bot.onButton("ban") { handled += it.customId }
        bot.send(staff, confirm(id)).getOrThrow()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { bot.awaitButton(id, 1.minutes) { true } }
        discord.pressButton(id)
        val press = waiting.await().getOrThrow()
        assertEquals(id, press.customId)
        assertTrue(handled.isEmpty())
        press.update(ClassicMessage("Banned."))
    }

    @Test
    fun `a collector that waits too long times out and stops collecting`() = runTest {
        val bot = bot()
        discord.addChannel(staff, "staff")
        val id = InteractionIds.unique("ban")
        bot.send(staff, confirm(id)).getOrThrow()
        val result = bot.awaitButton(id, 1.minutes) { true }
        assertInstanceOf(SculkFailure.Timeout::class.java, result)
        bot.onButton("ban") { it.reply(ClassicMessage("Too late.")) }
        assertInstanceOf(FakeAnswer.Reply::class.java, discord.pressButton(id).awaitAnswer())
    }

    @Test
    fun `a filter leaves other users' presses to the handlers`() = runTest {
        val bot = bot()
        discord.addChannel(staff, "staff")
        val id = InteractionIds.unique("ban")
        bot.send(staff, confirm(id)).getOrThrow()
        bot.onButton("ban") { it.reply(ClassicMessage("Not your button."), ephemeral = true) }
        // The handler answers on a real I/O thread, so this test waits in real time, not runTest's virtual clock.
        withContext(Dispatchers.IO) {
            val waiting = async(start = CoroutineStart.UNDISPATCHED) { bot.awaitButton(id, 1.minutes) { it.user.id == Snowflake(5) } }
            val stranger = discord.pressButton(id).awaitAnswer() as FakeAnswer.Reply
            assertEquals("Not your button.", (stranger.message as ClassicMessage).content)
            discord.pressButton(id, user = DiscordUser(Snowflake(5), "owner"))
            assertEquals(Snowflake(5), waiting.await().getOrThrow().user.id)
        }
    }

    @Test
    fun `a staff button refuses a member without the permission and anyone outside a guild`() = runTest {
        val bot = bot()
        discord.addChannel(staff, "staff")
        bot.send(staff, confirm("ban:steve")).getOrThrow()
        val banned = CopyOnWriteArrayList<Snowflake>()
        bot.onButton("ban") { press ->
            if (!press.requirePermissions(DiscordPermissions.BAN_MEMBERS)) return@onButton
            banned += press.user.id
            press.reply(ClassicMessage("Banned."))
        }
        val moderator = DiscordMember(emptySet(), DiscordPermissions.BAN_MEMBERS and DiscordPermissions.KICK_MEMBERS)
        val member = DiscordMember(setOf(Snowflake(7)), DiscordPermissions.SEND_MESSAGES)

        withContext(Dispatchers.IO) {
            val refused = discord.pressButton("ban:steve", user = DiscordUser(Snowflake(2), "eve"), member = member).awaitAnswer()
            val outside = discord.pressButton("ban:steve", user = DiscordUser(Snowflake(3), "dm")).awaitAnswer()
            discord.pressButton("ban:steve", user = DiscordUser(Snowflake(4), "mod"), member = moderator).awaitAnswer()

            assertTrue((refused as FakeAnswer.Reply).ephemeral)
            assertTrue((outside as FakeAnswer.Reply).ephemeral)
        }
        assertEquals(listOf(Snowflake(4)), banned.toList())
    }

    @Test
    fun `an administrator holds every permission and only an administrator meets administrators only`() {
        val admin = DiscordMember(emptySet(), DiscordPermissions.ADMINISTRATOR)
        val manager = DiscordMember(setOf(Snowflake(9)), DiscordPermissions.MANAGE_GUILD)

        assertTrue(admin.has(DiscordPermissions.BAN_MEMBERS and DiscordPermissions.MANAGE_ROLES))
        assertTrue(admin.has(DiscordPermissions.ADMINISTRATORS_ONLY))
        assertTrue(manager.has(DiscordPermissions.MANAGE_GUILD))
        assertFalse(manager.has(DiscordPermissions.ADMINISTRATORS_ONLY))
        assertFalse(manager.has(DiscordPermissions.MANAGE_GUILD and DiscordPermissions.BAN_MEMBERS))
    }

    @Test
    fun `requireRoles accepts a member holding any of the roles`() = runTest {
        val bot = bot()
        bot.registerCommands(listOf(SlashCommand("purge", "Purge messages"))).getOrThrow()
        val ran = CopyOnWriteArrayList<Snowflake>()
        bot.onCommand("purge") { command ->
            if (!command.requireRoles(anyOf = setOf(Snowflake(20), Snowflake(21)))) return@onCommand
            ran += command.user.id
            command.reply(ClassicMessage("Purged."))
        }
        withContext(Dispatchers.IO) {
            discord.runCommand("purge", member = DiscordMember(setOf(Snowflake(5)), DiscordPermissions.SEND_MESSAGES)).awaitAnswer()
            discord.runCommand(
                "purge",
                user = DiscordUser(Snowflake(8), "helper"),
                member = DiscordMember(setOf(Snowflake(21)), DiscordPermissions.SEND_MESSAGES),
            ).awaitAnswer()
        }
        assertEquals(listOf(Snowflake(8)), ran.toList())
    }

    @Test
    fun `the longest matching prefix handles a button`() = runTest {
        val bot = bot()
        discord.addChannel(staff, "staff")
        bot.send(staff, confirm("shop:buy:diamond")).getOrThrow()
        bot.onButton("shop") { it.reply(ClassicMessage("shop")) }
        bot.onButton("shop:buy") { it.reply(ClassicMessage("buy")) }
        val answer = discord.pressButton("shop:buy:diamond").awaitAnswer() as FakeAnswer.Reply
        assertEquals("buy", (answer.message as ClassicMessage).content)
        assertThrows<IllegalStateException> { bot.onButton("shop") {} }
    }

    @Test
    fun `a modal opened by a button submits radio and checkbox values`() = runTest {
        val bot = bot()
        discord.addChannel(staff, "staff")
        bot.send(staff, confirm("report")).getOrThrow()
        val form = Modal(
            "report-form",
            "Report",
            listOf(
                Label("Reason", RadioGroup("reason", listOf(ChoiceOption("grief", "Griefing"), ChoiceOption("chat", "Chat")))),
                Label("Evidence", CheckboxGroup("evidence", listOf(ChoiceOption("video", "Video"), ChoiceOption("logs", "Logs")))),
                Label("Urgent", Checkbox("urgent")),
            ),
        )
        bot.onButton("report") { it.openModal(form) }
        bot.onModal("report-form") { submit ->
            val summary = "${submit.choice("reason")} ${submit.choices("evidence")} ${submit.checked("urgent")}"
            submit.reply(ClassicMessage(DiscordMarkdown.render("<s>", "s" to summary)))
        }
        assertInstanceOf(FakeAnswer.ModalOpened::class.java, discord.pressButton("report").awaitAnswer())
        val values = mapOf(
            "reason" to ModalValue.Radio("chat"),
            "evidence" to ModalValue.Checkboxes(listOf("video", "logs")),
            "urgent" to ModalValue.Checked(true),
        )
        val answer = discord.submitModal("report-form", values).awaitAnswer() as FakeAnswer.Reply
        assertEquals("chat \\[video, logs\\] true", (answer.message as ClassicMessage).content)
    }

    @Test
    fun `an interaction is answered once and followed up only after an answer`() = runTest {
        val bot = bot()
        bot.registerCommands(listOf(SlashCommand("ping", "Ping"))).getOrThrow()
        val results = CopyOnWriteArrayList<SculkResult<*>>()
        val done = CompletableDeferred<Unit>()
        bot.onCommand("ping") { interaction ->
            results += interaction.followUp(ClassicMessage("early"))
            results += interaction.defer()
            results += interaction.reply(ClassicMessage("again"))
            results += interaction.editReply(ClassicMessage("pong"))
            done.complete(Unit)
        }
        val ping = discord.runCommand("ping")
        assertInstanceOf(FakeAnswer.Deferred::class.java, ping.awaitAnswer())
        withContext(Dispatchers.IO) { withTimeout(5.seconds) { done.await() } }
        assertInstanceOf(SculkResult.Success::class.java, results[3])
        assertInstanceOf(DiscordFailure.InteractionExpired::class.java, results[0])
        assertInstanceOf(SculkResult.Success::class.java, results[1])
        assertInstanceOf(DiscordFailure.InteractionExpired::class.java, results[2])
    }

    @Test
    fun `an interaction beyond the handler cap is answered busy and runs no handler`() = runTest {
        val bot = DiscordBot.open(scope, discord, maxConcurrentHandlers = 1).getOrThrow()
        bot.registerCommands(listOf(SlashCommand("slow", "Slow"))).getOrThrow()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val ran = AtomicInteger()
        bot.onCommand("slow") { interaction ->
            ran.incrementAndGet()
            started.complete(Unit)
            release.await()
            interaction.reply(ClassicMessage("done"))
        }
        val first = discord.runCommand("slow")
        withContext(Dispatchers.IO) { withTimeout(5.seconds) { started.await() } }
        val second = discord.runCommand("slow").awaitAnswer() as FakeAnswer.Reply
        assertTrue(second.ephemeral)
        assertTrue((second.message as ClassicMessage).content?.contains("busy") == true)
        release.complete(Unit)
        assertEquals("done", ((first.awaitAnswer() as FakeAnswer.Reply).message as ClassicMessage).content)
        assertEquals(1, ran.get())
    }

    @Test
    fun `a hidden channel reports no name and cannot be sent to`() = runTest {
        val bot = bot()
        discord.addChannel(staff, "staff-secret", hidden = true)
        val info = bot.channel(staff).getOrThrow()
        assertTrue(info.hidden)
        assertNull(info.name)
        assertInstanceOf(DiscordFailure.NoSuchChannel::class.java, bot.send(staff, ClassicMessage("hi")))
    }

    @Test
    fun `invalid commands are refused before reaching the backend`() = runTest {
        val bot = bot()
        val bad = SlashCommand(
            "Bad Name",
            "",
            listOf(
                CommandOption.Text("opt", "Optional"),
                CommandOption.Text("req", "Required", required = true, choices = listOf(Choice("a", "a")), autocomplete = true),
            ),
        )
        val failure = bot.registerCommands(
            listOf(bad, ContextMenuCommand(ContextMenuCommand.Target.USER, "Report user")),
        ) as DiscordFailure.Invalid
        val problems = failure.problems
        assertTrue(problems.any { "name 'Bad Name' is not 1 to 32" in it }, problems.toString())
        assertTrue(problems.any { "description is not 1 to 100" in it }, problems.toString())
        assertTrue(problems.any { "required option after an optional one" in it }, problems.toString())
        assertTrue(problems.any { "both choices and autocomplete" in it }, problems.toString())
        assertNull(discord.globalCommands)
    }

    @Test
    fun `the fake refuses what no user could do`() = runTest {
        bot()
        assertThrows<IllegalArgumentException> { discord.runCommand("never-registered") }
        assertThrows<IllegalArgumentException> { discord.pressButton("no-such-button") }
        assertThrows<IllegalArgumentException> { discord.submitModal("never-opened", emptyMap()) }
    }

    @Test
    fun `closing the scope logs the bot out and ends waiting collectors`() = runTest {
        val bot = bot()
        discord.addChannel(staff, "staff")
        bot.send(staff, confirm("c:1")).getOrThrow()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { bot.awaitButton("c:1", 1.minutes) { true } }
        scope.close()
        assertInstanceOf(SculkFailure.Closed::class.java, waiting.await())
        assertTrue(bot.isClosed)
        assertInstanceOf(SculkFailure.Closed::class.java, bot.send(staff, confirm("c:2")))
        assertTrue(!discord.isConnected)
    }

    @Test
    fun `an injected Discord failure or timeout reaches the bot's caller and nothing is sent`() = runTest {
        val bot = bot()
        discord.addChannel(staff, "staff")
        val rateLimited = DiscordFailure.Rejected(429, 0, "You are being rate limited.")
        discord.faults.failNext(rateLimited, matching = "send")
        discord.faults.timeOutNext(matching = "send")

        assertEquals(rateLimited, bot.send(staff, ClassicMessage("one")))
        assertInstanceOf(SculkFailure.Timeout::class.java, bot.send(staff, ClassicMessage("two")))
        bot.send(staff, ClassicMessage("three")).getOrThrow()

        assertEquals(listOf("three"), discord.sent.map { (it.message as ClassicMessage).content })
        assertThrows<IllegalArgumentException> { discord.faults.dropNext() }
    }

    @Test
    fun `an injected failure of an interaction's reply is what the handler's reply returns`() = runTest {
        val bot = bot()
        bot.registerCommands(listOf(SlashCommand("ping", "Ping"))).getOrThrow()
        val replied = CompletableDeferred<SculkResult<Unit>>()
        bot.onCommand("ping") { interaction -> replied.complete(interaction.reply(ClassicMessage("pong"))) }
        discord.faults.timeOutNext(matching = "reply")

        discord.runCommand("ping")

        assertInstanceOf(SculkFailure.Timeout::class.java, withContext(Dispatchers.IO) { withTimeout(5.seconds) { replied.await() } })
    }
}
