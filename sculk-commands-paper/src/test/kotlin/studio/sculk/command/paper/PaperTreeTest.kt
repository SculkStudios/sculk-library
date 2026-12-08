package studio.sculk.command.paper

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.LiteralMessage
import io.papermc.paper.command.brigadier.CommandSourceStack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.yield
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.command.CommandSender
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.command.CommandMessages
import studio.sculk.command.SuggestionRunner
import studio.sculk.command.command
import studio.sculk.text.Text
import java.lang.reflect.Proxy

/** The Brigadier tree Paper receives, checked without a server: what each sender may run and is shown. */
class PaperTreeTest {
    private val eco = command("eco") {
        permission = "eco.use"
        val target = word("player")
        executes {}
        after(target) {
            permission = "eco.admin"
            literal("give") {
                integer("amount", min = 1)
                executes {}
            }
        }
        after(target) {
            literal("balance") { executes {} }
        }
    }

    private val dispatcher = CommandDispatcher<CommandSourceStack>().apply {
        root.addChild(PaperTreeCompiler { _, _, _ -> 1 }.compile(eco))
    }

    @Test
    fun `a sender with only the use permission can neither run nor see a branch an after block guards`() {
        val user = stack("eco.use")
        assertFalse(runs("eco Steve give 1", user))
        assertTrue(runs("eco Steve balance", user))
        assertTrue(runs("eco Steve", user))
        assertEquals(setOf("balance"), shown(user))
        val admin = stack("eco.use", "eco.admin")
        assertTrue(runs("eco Steve give 1", admin))
        assertEquals(setOf("balance", "give"), shown(admin))
    }

    @Test
    fun `an argument Paper converts fails with the registry's invalid-argument message, the input printed as text`() {
        val messages = CommandMessages(invalidArgument = "Ungültig: <argument> erwartet <expected>, nicht <found>.")
        val plain = PlainTextComponentSerializer.plainText()
        val compiler = PaperTreeCompiler(Text.DEFAULT, messages, { LiteralMessage(plain.serialize(it)) }) { _, _, _ -> 1 }
        val tags = CommandDispatcher<CommandSourceStack>().apply {
            root.addChild(compiler.compile(command("tag") { string("name", maxLength = 3).also { executes {} } }))
        }
        val parsed = tags.parse("tag \"<red>long\"", stack())
        assertEquals(
            listOf("Ungültig: <name> erwartet a word or quoted text of at most 3 characters, nicht '<red>long'."),
            parsed.exceptions.values.map { it.rawMessage.string },
        )
        // Where the refused value starts, so vanilla prints `tag <--[HERE]` under the message.
        assertEquals(4, parsed.exceptions.values.single().cursor)
    }

    @Test
    fun `a suspending provider's completions reach Paper with their tooltips`() {
        val plain = PlainTextComponentSerializer.plainText()
        val runner = SuggestionRunner(CoroutineScope(SupervisorJob()), Dispatchers.Unconfined)
        val compiler =
            PaperTreeCompiler(Text.DEFAULT, CommandMessages.DEFAULT, { LiteralMessage(plain.serialize(it)) }, runner::run) { _, _, _ ->
                1
            }
        val homes = CommandDispatcher<CommandSourceStack>().apply {
            root.addChild(
                compiler.compile(
                    command("home") {
                        word("name").suggests {
                            yield()
                            add("base", "<muted>in world")
                            add("mine")
                        }.also { executes {} }
                    },
                ),
            )
        }
        val offered = homes.getCompletionSuggestions(homes.parse("home ", stack())).join().list
        assertEquals(listOf("base" to "in world", "mine" to null), offered.map { it.text to it.tooltip?.string })
    }

    @Test
    fun `a case-sensitive choice becomes one literal per value, which the client checks as it is typed`() {
        val delivered = mutableListOf<Any?>()
        val compiler = PaperTreeCompiler { _, path, _ ->
            delivered += path.single().literal
            1
        }
        val modes = CommandDispatcher<CommandSourceStack>().apply {
            root.addChild(
                compiler.compile(
                    command("mode") {
                        choice("mode", mapOf("survival" to 0, "creative" to 1), ignoreCase = false).also { executes {} }
                    },
                ),
            )
        }
        assertEquals(setOf("survival", "creative"), modes.root.getChild("mode").children.map { it.name }.toSet())
        modes.execute("mode creative", stack())
        assertTrue(modes.parse("mode CREATIVE", stack()).context.command == null)
        assertEquals(listOf<Any?>(1), delivered)
    }

    @Test
    fun `an optional argument in the middle may be left out, and Paper reads the rest in its place`() {
        val delivered = mutableListOf<List<String>>()
        val compiler = PaperTreeCompiler { _, path, _ ->
            delivered += path.map { it.node.name }
            1
        }
        val gives = CommandDispatcher<CommandSourceStack>().apply {
            root.addChild(
                compiler.compile(
                    command("give") {
                        word("player").optional { source.name }
                        word("item")
                        executes {}
                    },
                ),
            )
        }
        gives.execute("give diamond", stack())
        gives.execute("give Alex diamond", stack())
        assertEquals(listOf(listOf("item"), listOf("player", "item")), delivered)
    }

    @Test
    fun `a value Paper converts is explained as it is typed, with the registry's message`() {
        val plain = PlainTextComponentSerializer.plainText()
        val compiler = PaperTreeCompiler(Text.DEFAULT, CommandMessages.DEFAULT, { LiteralMessage(plain.serialize(it)) }) { _, _, _ -> 1 }
        val mutes = CommandDispatcher<CommandSourceStack>().apply {
            root.addChild(compiler.compile(command("mute") { duration("length").also { executes {} } }))
        }
        val offered = mutes.getCompletionSuggestions(mutes.parse("mute 5x", stack())).join().list
        assertEquals(
            listOf("5x" to "Invalid <length>: expected a duration such as 90s, 5m or 1h30m, found '5x'."),
            offered.map {
                it.text to it.tooltip?.string
            },
        )
    }

    private fun runs(input: String, source: CommandSourceStack): Boolean {
        val parsed = dispatcher.parse(input, source)
        return !parsed.reader.canRead() && parsed.context.command != null
    }

    // What the client's tree holds after /eco <player>: the server sends only nodes the sender can use.
    private fun shown(source: CommandSourceStack): Set<String> =
        dispatcher.root.getChild("eco").getChild("player").children.filter { it.canUse(source) }.map { it.name }.toSet()

    private fun stack(vararg granted: String): CommandSourceStack {
        val sender = fake(CommandSender::class.java) { name, args ->
            when (name) {
                "hasPermission" -> args?.get(0) in granted

                "isPermissionSet" -> args?.get(0) in granted

                "isOp" -> false

                "getName" -> "User"

                // A pointer such as the locale, which a console-like sender does not have.
                "get" -> java.util.Optional.empty<Any>()

                else -> error("the test sender cannot answer $name")
            }
        }
        return fake(CommandSourceStack::class.java) { name, _ ->
            when (name) {
                "getSender" -> sender
                "getExecutor" -> null
                else -> error("the test stack cannot answer $name")
            }
        }
    }

    private fun <T> fake(type: Class<T>, answer: (String, Array<out Any?>?) -> Any?): T = type.cast(
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args ->
            when (method.name) {
                "equals" -> self === args?.get(0)
                "hashCode" -> System.identityHashCode(self)
                "toString" -> "fake ${type.simpleName}"
                else -> answer(method.name, args)
            }
        },
    )
}
