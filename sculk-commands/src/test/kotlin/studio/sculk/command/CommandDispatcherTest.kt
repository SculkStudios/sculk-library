package studio.sculk.command

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeCommandSource
import studio.sculk.testkit.FakeCooldownStore
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class CommandDispatcherTest {
    private val clock = FakeClock()
    private val dispatcher = CommandDispatcher(clock = clock)
    private val steve = FakeCommandSource("Steve")
    private val console = FakeCommandSource.console()
    private val plain = PlainTextComponentSerializer.plainText()

    private fun register(spec: CommandSpec) = dispatcher.register(spec)

    @Test
    fun `an executor reads its arguments with their declared types`() = runTest {
        var paid: Pair<String, Double>? = null
        register(
            command("pay") {
                val target = word("player")
                val amount = double("amount", min = 0.01)
                executes { paid = this[target] to this[amount] }
            },
        )
        assertEquals(CommandResult.Success, dispatcher.execute(steve, "/pay Alex 12.5"))
        assertEquals("Alex" to 12.5, paid)
    }

    @Test
    fun `an optional trailing argument reads its default when left out`() = runTest {
        val seen = mutableListOf<Int>()
        register(
            command("heal") {
                val amount = integer("amount", min = 1, max = 20).optional(20)
                executes { seen += this[amount] }
            },
        )
        dispatcher.execute(steve, "heal")
        dispatcher.execute(steve, "heal 5")
        assertEquals(listOf(20, 5), seen)
        assertEquals(listOf("/heal [amount]"), dispatcher.usage(dispatcher.commands.single(), steve))
    }

    @Test
    fun `an optional argument without a default reads as null and reports whether it was typed`() = runTest {
        val seen = mutableListOf<String?>()
        register(
            command("balance") {
                val target = word("player").optional()
                executes {
                    seen += this[target]
                    check(isPresent(target) == (this[target] != null))
                }
            },
        )
        dispatcher.execute(steve, "balance")
        dispatcher.execute(steve, "balance Alex")
        assertEquals(listOf(null, "Alex"), seen)
    }

    @Test
    fun `literals branch the command, and aliases reach the same branch`() = runTest {
        val ran = mutableListOf<String>()
        register(
            command("economy", "eco") {
                literal("give", "add") { executes { ran += "give" } }
                literal("take") { executes { ran += "take" } }
            },
        )
        dispatcher.execute(steve, "economy give")
        dispatcher.execute(steve, "eco add")
        dispatcher.execute(steve, "eco take")
        assertEquals(listOf("give", "give", "take"), ran)
    }

    @Test
    fun `a literal matches only in the case it was declared, as Brigadier's literals do`() = runTest {
        register(command("economy", "eco") { literal("give", "add") { executes {} } })
        listOf("eco GIVE", "eco Add").forEach { input ->
            assertTrue(dispatcher.execute(steve, input) is CommandResult.UnknownCommand, input)
        }
        assertEquals(CommandResult.Success, dispatcher.execute(steve, "eco add"))
    }

    @Test
    fun `the command name and its aliases match exactly by default, as Paper 26's dispatchCommand does`() = runTest {
        register(command("economy", "eco") { literal("give") { executes {} } })
        listOf("eco give", "economy give", "/eco give").forEach { input ->
            assertEquals(CommandResult.Success, dispatcher.execute(steve, input), input)
        }
        listOf("ECO give", "Economy give", "/eCo give").forEach { input ->
            assertTrue(dispatcher.execute(steve, input) is CommandResult.UnknownCommand, input)
        }
    }

    @Test
    fun `a platform that ignores the case of the command name runs it in any case, while later words still match exactly`() = runTest {
        val lenient = CommandDispatcher(labelCase = LabelCase.IGNORE_CASE)
        lenient.register(command("economy", "eco") { literal("give") { executes {} } })
        listOf("ECO give", "Economy give", "/eCo give").forEach { input ->
            assertEquals(CommandResult.Success, lenient.execute(steve, input), input)
        }
        assertTrue(lenient.execute(steve, "ECO GIVE") is CommandResult.UnknownCommand)
    }

    @Test
    fun `a word holds only the characters a server reads unquoted`() = runTest {
        register(command("warp") { word("name").also { executes {} } })
        assertEquals(CommandResult.Success, dispatcher.execute(steve, "warp Spawn_1.a-b+c"))
        listOf("café", "a:b", "a/b", "#home", "\"home\"").forEach { name ->
            assertTrue(dispatcher.execute(steve, "warp $name") is CommandResult.InvalidArgument, name)
        }
        steve.clearMessages()
        dispatcher.execute(steve, "warp #home")
        assertEquals(
            listOf("Invalid <name>: expected a word, using only letters, digits and _ - . +, found '#home'.\nwarp #home<--[HERE]"),
            steve.plainMessages,
        )
    }

    @Test
    fun `text a server refuses unquoted is accepted once quoted`() = runTest {
        val seen = mutableListOf<String>()
        register(command("tag") { string("colour").also { colour -> executes { seen += this[colour] } } })
        assertTrue(dispatcher.execute(steve, "tag #ff0000") is CommandResult.InvalidArgument)
        assertEquals(CommandResult.Success, dispatcher.execute(steve, "tag \"#ff0000\""))
        assertEquals(listOf("#ff0000"), seen)
    }

    @Test
    fun `a key keeps its namespace, which Paper reads natively`() = runTest {
        val seen = mutableListOf<String>()
        register(command("sound") { key("sound").also { sound -> executes { seen += this[sound].asString() } } })
        assertEquals(CommandResult.Success, dispatcher.execute(steve, "sound minecraft:block.note_block.bell"))
        assertEquals(listOf("minecraft:block.note_block.bell"), seen)
    }

    @Test
    fun `an invalid argument names the argument, what was expected and what was typed`() = runTest {
        register(command("heal") { integer("amount", min = 1, max = 20).also { executes {} } })
        val result = dispatcher.execute(steve, "heal 50") as CommandResult.InvalidArgument
        assertEquals("amount", result.argument)
        assertEquals(listOf("Invalid <amount>: expected a whole number from 1 to 20, found '50'.\nheal 50<--[HERE]"), steve.plainMessages)
    }

    @Test
    fun `input that stops early shows how to finish it`() = runTest {
        register(
            command("pay") {
                val target = word("player")
                integer("amount").also { executes { this[target] } }
            },
        )
        assertTrue(dispatcher.execute(steve, "pay Alex") is CommandResult.Incomplete)
        assertEquals(listOf("Incomplete command. Usage: /pay <player> <amount>"), steve.plainMessages)
    }

    @Test
    fun `a sender without the permission is told the command does not exist`() = runTest {
        register(
            command("ban") {
                permission = "mod.ban"
                word("player").also { executes {} }
            },
        )
        assertTrue(dispatcher.execute(steve, "ban Alex") is CommandResult.UnknownCommand)
        assertEquals(emptyList<String>(), dispatcher.suggest(steve, "ba"))
        steve.grant("mod.ban")
        assertEquals(CommandResult.Success, dispatcher.execute(steve, "ban Alex"))
    }

    @Test
    fun `a branch's permission hides only that branch`() = runTest {
        register(
            command("warp") {
                executes {}
                literal("set") {
                    permission = "warp.admin"
                    executes {}
                }
            },
        )
        assertEquals(listOf("/warp"), dispatcher.usage(dispatcher.commands.single(), steve))
        assertTrue(dispatcher.execute(steve, "warp set") is CommandResult.UnknownCommand)
        assertEquals(listOf("/warp", "/warp set"), dispatcher.usage(dispatcher.commands.single(), console))
    }

    @Test
    fun `a players-only executor refuses the console`() = runTest {
        register(command("fly") { player {} })
        assertEquals(CommandResult.WrongSender(setOf(SenderKind.PLAYER)), dispatcher.execute(console, "fly"))
        assertEquals(listOf("Only players can run this command."), console.plainMessages)
        assertEquals(CommandResult.Success, dispatcher.execute(steve, "fly"))
    }

    @Test
    fun `each sender runs the body declared for its kind, and any other sender the executes body`() = runTest {
        val ran = mutableListOf<String>()
        register(
            command("home") {
                player { ran += "player ${uniqueId == steve.uniqueId}" }
                console { ran += "console" }
                executes { ran += "anyone ${source.kind}" }
            },
        )
        dispatcher.execute(steve, "home")
        dispatcher.execute(console, "home")
        dispatcher.execute(FakeCommandSource("Rcon", SenderKind.REMOTE), "home")
        dispatcher.execute(FakeCommandSource("Block", SenderKind.BLOCK), "home")
        assertEquals(listOf("player true", "console", "console", "anyone BLOCK"), ran)
    }

    @Test
    fun `a sender no body accepts is told who may run the command, and no middleware runs for it`() = runTest {
        val block = FakeCommandSource("Block", SenderKind.BLOCK)
        register(
            command("purge") {
                cooldown(1.hours)
                console {}
                entity {}
            },
        )
        assertEquals(
            CommandResult.WrongSender(setOf(SenderKind.CONSOLE, SenderKind.REMOTE, SenderKind.ENTITY)),
            dispatcher.execute(block, "purge"),
        )
        assertEquals(listOf("This command is for the console and remote consoles and entities only."), block.plainMessages)
        assertEquals(
            CommandResult.WrongSender(setOf(SenderKind.CONSOLE, SenderKind.REMOTE, SenderKind.ENTITY)),
            dispatcher.execute(steve, "purge"),
        )
        assertEquals(CommandResult.Success, dispatcher.execute(console, "purge"))
    }

    @Test
    fun `two bodies for the same senders at one place are a wiring bug`() {
        assertThrows<IllegalStateException> {
            command("home") {
                executes {}
                executes {}
            }
        }
        assertThrows<IllegalStateException> {
            command("home") {
                player {}
                player {}
            }
        }
    }

    @Test
    fun `failing a command shows its reason and is not an error`() = runTest {
        register(command("buy") { executes { fail("<danger>You need <price> coins.", "price" to 50) } })
        val result = dispatcher.execute(steve, "buy")
        assertTrue(result is CommandResult.Failed)
        assertEquals(listOf("You need 50 coins."), steve.plainMessages)
    }

    @Test
    fun `an executor that throws gives the sender a generic message and keeps the cause for the log`() = runTest {
        register(command("crash") { executes { error("database is down") } })
        val result = dispatcher.execute(steve, "crash") as CommandResult.Error
        assertEquals("database is down", result.cause.message)
        assertEquals(listOf("Something went wrong running this command; the server log has the details."), steve.plainMessages)
    }

    @Test
    fun `a value in a reply is printed, never obeyed as markup`() = runTest {
        register(command("echo") { greedy("text").also { text -> executes { reply("<primary>You said: <text>", "text" to this[text]) } } })
        dispatcher.execute(steve, "echo <red><click:run_command:'/op Steve'>hi")
        assertEquals(listOf("You said: <red><click:run_command:'/op Steve'>hi"), steve.plainMessages)
    }

    @Test
    fun `a greedy argument takes the rest of the line and a quoted string keeps its spaces`() = runTest {
        val seen = mutableListOf<String>()
        register(
            command("note") {
                string("title").also { title ->
                    greedy("body").also { body ->
                        executes {
                            seen +=
                                this[title] + "|" + this[body]
                        }
                    }
                }
            },
        )
        dispatcher.execute(steve, """note "shopping list" eggs, milk and bread""")
        assertEquals(listOf("shopping list|eggs, milk and bread"), seen)
    }

    @Test
    fun `a cooldown lets each sender run the command once per period and says how long is left`() = runTest {
        var runs = 0
        register(
            command("kit") {
                cooldown(10.minutes)
                executes { runs++ }
            },
        )
        dispatcher.execute(steve, "kit")
        clock.advance(4.minutes)
        dispatcher.execute(steve, "kit")
        dispatcher.execute(console, "kit")
        assertEquals(2, runs)
        assertEquals(listOf("You can use this again in 6m."), steve.plainMessages)
        clock.advance(6.minutes)
        dispatcher.execute(steve, "kit")
        assertEquals(3, runs)
    }

    @Test
    fun `a failed run still starts the cooldown, so a side effect before the failure cannot be repeated`() = runTest {
        var attempts = 0
        register(
            command("claim") {
                cooldown(1.hours)
                executes {
                    attempts++
                    fail("Not yet.")
                }
            },
        )
        dispatcher.execute(steve, "claim")
        dispatcher.execute(steve, "claim")
        assertEquals(1, attempts)
        clock.advance(1.hours)
        dispatcher.execute(steve, "claim")
        assertEquals(2, attempts)
    }

    @Test
    fun `a second run while the first is still suspended is refused by the cooldown`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var runs = 0
        register(
            command("kit") {
                cooldown(10.minutes)
                executes {
                    runs++
                    gate.await()
                }
            },
        )
        val first = async(start = CoroutineStart.UNDISPATCHED) { dispatcher.execute(steve, "kit") }
        dispatcher.execute(steve, "kit")
        gate.complete(Unit)
        assertEquals(CommandResult.Success, first.await())
        assertEquals(1, runs)
        assertEquals(listOf("You can use this again in 10m."), steve.plainMessages)
    }

    @Test
    fun `a run that throws or is cancelled still starts the cooldown`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var attempts = 0
        register(
            command("claim") {
                cooldown(1.hours)
                executes {
                    attempts++
                    if (attempts == 1) error("database is down")
                    if (attempts == 2) gate.await()
                }
            },
        )
        assertTrue(dispatcher.execute(steve, "claim") is CommandResult.Error)
        assertEquals(CommandResult.Success, dispatcher.execute(steve, "claim"))
        assertEquals(1, attempts)
        clock.advance(1.hours)
        launch(start = CoroutineStart.UNDISPATCHED) { dispatcher.execute(steve, "claim") }.cancelAndJoin()
        dispatcher.execute(steve, "claim")
        assertEquals(2, attempts)
    }

    @Test
    fun `a middleware that calls proceed twice runs the executor once and fails the command`() = runTest {
        var runs = 0
        register(
            command("pay") {
                use { _, proceed ->
                    proceed()
                    proceed()
                }
                executes { runs++ }
            },
        )
        assertTrue(dispatcher.execute(steve, "pay") is CommandResult.Error)
        assertEquals(1, runs)
    }

    @Test
    fun `a cooldown kept in a shared store holds a sender off across servers, and only under its own command`() = runTest {
        val store = FakeCooldownStore()
        var runs = 0
        register(
            command("daily") {
                cooldown(1.hours, store = store)
                executes { runs++ }
            },
        )
        register(
            command("weekly") {
                cooldown(1.hours, store = store)
                executes { runs++ }
            },
        )
        val otherServer = CommandDispatcher().apply {
            register(
                command("daily") {
                    cooldown(1.hours, store = store)
                    executes { runs++ }
                },
            )
        }
        dispatcher.execute(steve, "daily")
        otherServer.execute(steve, "daily")
        dispatcher.execute(steve, "weekly")
        assertEquals(2, runs)
        assertEquals(setOf("daily:${steve.uniqueId}", "weekly:${steve.uniqueId}"), store.running)
        store.expire("daily:${steve.uniqueId}")
        otherServer.execute(steve, "daily")
        assertEquals(3, runs)
    }

    @Test
    fun `a cooldown per argument value holds each value apart, and the bypass permission skips it`() = runTest {
        val claimed = mutableListOf<String>()
        register(
            command("kit") {
                val kit = word("kit")
                cooldown(1.hours, kit, bypass = "kits.nocooldown")
                executes { claimed += this[kit] }
            },
        )
        dispatcher.execute(steve, "kit food")
        dispatcher.execute(steve, "kit tools")
        dispatcher.execute(steve, "kit food")
        assertEquals(listOf("food", "tools"), claimed)
        steve.grant("kits.nocooldown")
        dispatcher.execute(steve, "kit food")
        assertEquals(listOf("food", "tools", "food"), claimed)
    }

    @Test
    fun `a rate limit allows a burst within its window, then holds the sender until the oldest run leaves it`() = runTest {
        var runs = 0
        register(
            command("ping") {
                rateLimit(3, 10.seconds)
                executes { runs++ }
            },
        )
        repeat(4) { dispatcher.execute(steve, "ping") }
        assertEquals(3, runs)
        assertEquals(listOf("You are using this too often; try again in 10s."), steve.plainMessages)
        clock.advance(10.seconds)
        repeat(4) { dispatcher.execute(steve, "ping") }
        assertEquals(6, runs)
    }

    @Test
    fun `senders without a unique id share a cooldown only with the same kind and name`() = runTest {
        var runs = 0
        register(
            command("kit") {
                cooldown(10.minutes)
                executes { runs++ }
            },
        )
        dispatcher.execute(console, "kit")
        dispatcher.execute(FakeCommandSource("@", SenderKind.BLOCK), "kit")
        dispatcher.execute(FakeCommandSource("@", SenderKind.BLOCK), "kit")
        assertEquals(2, runs)
    }

    @Test
    fun `expired cooldowns and unanswered confirmations are forgotten`() = runTest {
        val cooldown = Cooldown(1.minutes)
        val confirmation = Confirmation(10.seconds)
        register(
            command("kit") {
                use(cooldown)
                executes {}
            },
        )
        register(
            command("reset") {
                use(confirmation)
                executes {}
            },
        )
        repeat(20) { index ->
            val player = FakeCommandSource("Player$index")
            dispatcher.execute(player, "kit")
            dispatcher.execute(player, "reset")
        }
        assertEquals(20, cooldown.trackedSenders)
        assertEquals(20, confirmation.trackedSenders)
        clock.advance(2.minutes)
        dispatcher.execute(steve, "kit")
        dispatcher.execute(steve, "reset")
        assertEquals(1, cooldown.trackedSenders)
        assertEquals(1, confirmation.trackedSenders)
    }

    @Test
    fun `a confirmed command runs only when repeated within the window`() = runTest {
        var resets = 0
        register(
            command("reset") {
                confirm(10.seconds)
                executes { resets++ }
            },
        )
        dispatcher.execute(steve, "reset")
        assertEquals(0, resets)
        assertEquals(listOf("Run the command again within 10s to confirm."), steve.plainMessages)
        dispatcher.execute(steve, "reset")
        assertEquals(1, resets)
        dispatcher.execute(steve, "reset")
        clock.advance(11.seconds)
        dispatcher.execute(steve, "reset")
        assertEquals(1, resets)
    }

    @Test
    fun `cooldown and confirm answer in the registry's messages, not the English defaults`() = runTest {
        val german = CommandDispatcher(
            messages = CommandMessages(cooldown = "Warte noch <remaining>.", confirm = "Bestätige binnen <window>."),
            clock = clock,
        )
        german.register(
            command("kit") {
                cooldown(1.minutes)
                executes {}
            },
        )
        german.register(
            command("reset") {
                confirm(10.seconds)
                executes {}
            },
        )
        german.execute(steve, "kit")
        german.execute(steve, "kit")
        german.execute(steve, "reset")
        assertEquals(listOf("Warte noch 1m.", "Bestätige binnen 10s."), steve.plainMessages)
    }

    @Test
    fun `middleware runs outermost first, and inner blocks inherit the outer block's`() = runTest {
        val order = mutableListOf<String>()
        fun named(name: String) = CommandMiddleware { _, proceed ->
            order += name
            proceed()
        }
        register(
            command("admin") {
                use(named("outer"))
                literal("reload") {
                    use(named("inner"))
                    executes { order += "body" }
                }
            },
        )
        dispatcher.execute(console, "admin reload")
        assertEquals(listOf("outer", "inner", "body"), order)
    }

    @Test
    fun `middleware that does not proceed stops the command`() = runTest {
        var ran = false
        register(
            command("maintenance") {
                use { context, _ -> context.reply("<warning>Closed for maintenance.") }
                executes { ran = true }
            },
        )
        dispatcher.execute(steve, "maintenance")
        assertFalse(ran)
        assertEquals(listOf("Closed for maintenance."), steve.plainMessages)
    }

    @Test
    fun `suggestions offer the words and values that fit, for that sender`() = runTest {
        register(
            command("gamemode") {
                val mode = choice("mode", mapOf("survival" to 0, "creative" to 1, "spectator" to 3))
                word("player").suggests("Steve", "Alex")
                executes { this[mode] }
            },
        )
        assertEquals(listOf("gamemode"), dispatcher.suggest(steve, "game"))
        assertEquals(listOf("spectator", "survival"), dispatcher.suggest(steve, "gamemode s"))
        assertEquals(listOf("Alex"), dispatcher.suggest(steve, "gamemode creative A"))
    }

    @Test
    fun `durations, choices and keys parse the way players write them`() = runTest {
        val seen = mutableListOf<Any>()
        register(
            command("mute") {
                val length = duration("length", max = 30.hours)
                val reason = choice("reason", mapOf("spam" to "Spam", "abuse" to "Abuse"))
                val sound = key("sound")
                executes { seen.add(listOf(this[length], this[reason], this[sound].asString())) }
            },
        )
        dispatcher.execute(console, "mute 1h30m SPAM block.note_block.bell")
        assertEquals(listOf(listOf(90.minutes, "Spam", "minecraft:block.note_block.bell")), seen)
        assertTrue(dispatcher.execute(console, "mute 31h spam x") is CommandResult.InvalidArgument)
    }

    @Test
    fun `generated help lists only the forms the sender may use`() = runTest {
        register(
            command("warp") {
                help()
                word("name").also { executes {} }
                literal("set") {
                    permission = "warp.admin"
                    word("name").also { executes {} }
                }
            },
        )
        dispatcher.execute(steve, "warp help")
        assertEquals(
            listOf("/warp · page 1 of 1", "/warp help [page] · Shows how to use this command", "/warp <name>"),
            steve.plainMessages,
        )
        dispatcher.execute(console, "warp help")
        assertEquals(
            listOf("/warp · page 1 of 1", "/warp help [page] · Shows how to use this command", "/warp <name>", "/warp set <name>"),
            console.plainMessages,
        )
    }

    @Test
    fun `help pages its forms, and each line fills in its form on click and explains its arguments on hover`() = runTest {
        register(
            command("kit") {
                description = "Kits for every occasion"
                help(pageSize = 2)
                literal("give") {
                    description = "Give a kit to a player"
                    val target = word("player").describe("Who receives the kit")
                    integer("amount", min = 1).optional(1)
                    flag("silent", 's', description = "Do not tell them")
                    executes { this[target] }
                }
                literal("list") { executes {} }
            },
        )
        dispatcher.execute(console, "kit help")
        val first = console.messages
        assertEquals(
            listOf(
                "/kit · page 1 of 2",
                "/kit help [page] · Shows how to use this command",
                "/kit give <player> [amount] [--silent] · Give a kit to a player",
                "next »",
            ),
            console.plainMessages,
        )
        val give = first[2]
        assertEquals(ClickEvent.suggestCommand("/kit give "), give.clickEvent())
        val hover = plain.serialize(give.hoverEvent()?.value() as Component)
        assertEquals(
            "Click to fill in /kit give <player> [amount] [--silent]\nplayer: Who receives the kit\namount: a whole number of at least 1\n--silent: Do not tell them",
            hover,
        )
        assertEquals(ClickEvent.runCommand("/kit help 2"), first[3].clickEvent())
        console.clearMessages()
        dispatcher.execute(console, "kit help 2")
        assertEquals(listOf("/kit · page 2 of 2", "/kit list · Kits for every occasion", "« previous"), console.plainMessages)
        console.clearMessages()
        dispatcher.execute(console, "kit help 3")
        assertEquals(listOf("There is no such page; help has 2."), console.plainMessages)
    }

    @Test
    fun `a command lists its forms with descriptions and the senders each one runs for`() {
        val spec = command("home") {
            description = "Go home"
            player {}
            literal("set") {
                description = "Set your home here"
                val name = word("name").describe("The home's name")
                executes { this[name] }
            }
        }
        val entries = spec.help(console)
        assertEquals(listOf("/home", "/home set <name>"), entries.map { it.usage })
        assertEquals(listOf("Go home", "Set your home here"), entries.map { it.description })
        assertEquals(setOf(SenderKind.PLAYER), entries[0].accepts)
        assertEquals("The home's name", entries[1].arguments.single().description)
    }

    @Test
    fun `an unknown command is reported, not ignored`() = runTest {
        assertTrue(dispatcher.execute(steve, "nothing here") is CommandResult.UnknownCommand)
        assertEquals(listOf("Unknown command. Type /help for a list."), steve.plainMessages)
    }
}
