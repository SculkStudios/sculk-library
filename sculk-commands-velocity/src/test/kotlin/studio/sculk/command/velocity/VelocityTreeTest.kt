package studio.sculk.command.velocity

import com.mojang.brigadier.CommandDispatcher
import com.velocitypowered.api.command.CommandSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.command.CommandResult
import studio.sculk.command.Suggestion
import studio.sculk.command.command
import studio.sculk.testkit.FakeCommandSource
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture

/** The Brigadier tree Velocity receives, checked without a proxy: what each sender may run and is shown. */
class VelocityTreeTest {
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

    private val senders = HashMap<CommandSource, FakeCommandSource>()

    private val dispatcher = CommandDispatcher<CommandSource>().apply {
        root.addChild(VelocityTreeCompiler({ senders.getValue(it) }, execute = { _, _, _ -> 1 }).compile(eco).build())
    }

    @Test
    fun `a sender with only the use permission can neither run nor see a branch an after block guards`() {
        val user = source("eco.use")
        assertFalse(runs("eco Steve give 1", user))
        assertTrue(runs("eco Steve balance", user))
        assertTrue(runs("eco Steve", user))
        assertEquals(setOf("balance"), shown(user))
        val admin = source("eco.use", "eco.admin")
        assertTrue(runs("eco Steve give 1", admin))
        assertEquals(setOf("balance", "give"), shown(admin))
    }

    @Test
    fun `a case-sensitive choice becomes one word per value, each delivering its value`() {
        val delivered = mutableListOf<Any?>()
        val modes = CommandDispatcher<CommandSource>().apply {
            val spec = command("mode") {
                choice("mode", mapOf("survival" to 0, "creative" to 1), ignoreCase = false).also { executes {} }
            }
            root.addChild(
                VelocityTreeCompiler({ senders.getValue(it) }, execute = { _, path, _ ->
                    delivered += path.single().literal
                    1
                }).compile(spec).build(),
            )
        }
        val user = source()
        assertEquals(setOf("survival", "creative"), modes.root.getChild("mode").children.map { it.name }.toSet())
        modes.execute("mode creative", user)
        assertFalse(runs(modes, "mode CREATIVE", user))
        assertEquals(listOf<Any?>(1), delivered)
    }

    @Test
    fun `a value the client receives as text is explained as it is typed`() {
        val mutes = CommandDispatcher<CommandSource>().apply {
            root.addChild(
                VelocityTreeCompiler({ senders.getValue(it) }, execute = { _, _, _ -> 1 })
                    .compile(command("mute") { duration("length").also { executes {} } })
                    .build(),
            )
        }
        val user = source()
        val offered = mutes.getCompletionSuggestions(mutes.parse("mute 5x", user)).join().list
        assertEquals(listOf("5x"), offered.map { it.text })
        assertTrue(offered.single().tooltip.string.contains("expected a duration"))
    }

    @Test
    fun `flags after optional words are read as flags, with the words before them kept`() {
        val delivered = mutableListOf<String>()
        val mails = CommandDispatcher<CommandSource>().apply {
            val spec = command("mail") {
                word("target").optional()
                word("reason").optional()
                flag("silent")
                executes {}
            }
            root.addChild(
                VelocityTreeCompiler({ senders.getValue(it) }, execute = { _, path, context ->
                    delivered += path.joinToString(" ") { bound ->
                        "${bound.node.name}=${bound.literal ?: context.getArgument(bound.node.name, String::class.java)}"
                    }
                    1
                }).compile(spec).build(),
            )
        }
        val user = source()
        listOf("mail", "mail Alex", "mail Alex spam", "mail --silent", "mail Alex --silent", "mail Alex --loud").forEach {
            mails.execute(it, user)
        }
        assertEquals(
            listOf(
                "",
                "target=Alex",
                "target=Alex reason=spam",
                "flags={silent=true}",
                "target=Alex flags={silent=true}",
                "target=Alex reason=--loud",
            ),
            delivered,
        )
        val offered = mails.getCompletionSuggestions(mails.parse("mail Alex --s", user)).join().list
        assertEquals(listOf("--silent"), offered.map { it.text })
    }

    @Test
    fun `a word the first optional argument refuses fills the next, and a word of its own never opens a guarded branch`() {
        val delivered = mutableListOf<String>()
        val refused = mutableListOf<CommandResult>()
        val spec = command("jail") {
            literal("list") { executes {} }
            val length = duration("length").optional()
            after(length) {
                permission = "jail.admin"
                choice("mode", mapOf("list" to 1, "hard" to 2), ignoreCase = false).optional()
                executes {}
            }
        }
        val notes = command("note") {
            duration("length").optional()
            word("reason").optional()
            executes {}
        }
        val jails = CommandDispatcher<CommandSource>().apply {
            val compiler = VelocityTreeCompiler(
                { senders.getValue(it) },
                refuse = { result, _ ->
                    refused += result
                    0
                },
                execute = { _, path, _ ->
                    delivered += path.joinToString(" ") { "${it.node.name}=${it.literal}" }
                    1
                },
            )
            listOf(spec, notes).forEach { root.addChild(compiler.compile(it).build()) }
        }
        val user = source()
        listOf("note 5m", "note spam", "note 5m spam", "jail list").forEach { assertEquals(1, jails.execute(it, user), it) }
        assertEquals(listOf("length=5m", "reason=spam", "length=5m reason=spam", ""), delivered)
        assertEquals(0, jails.execute("jail hard", user))
        assertEquals("length", (refused.single() as CommandResult.InvalidArgument).argument)
    }

    @Test
    fun `a completion the sender may not use is never asked for`() {
        var asked = 0
        val heals = CommandDispatcher<CommandSource>().apply {
            val spec = command("heal") {
                val target = word("player")
                after(target) {
                    permission = "heal.others"
                    word("reason").optional().suggests { add("secret") }
                    executes {}
                }
            }
            val compiler = VelocityTreeCompiler(
                { senders.getValue(it) },
                provide = { _, _ ->
                    asked++
                    CompletableFuture.completedFuture(listOf(Suggestion("secret")))
                },
                execute = { _, _, _ -> 1 },
            )
            root.addChild(compiler.compile(spec).build())
        }
        fun offered(user: CommandSource) = heals.getCompletionSuggestions(heals.parse("heal Steve ", user)).join().list.map { it.text }
        assertEquals(emptyList<String>(), offered(source()))
        assertEquals(0, asked)
        assertEquals(listOf("secret"), offered(source("heal.others")))
    }

    private fun runs(input: String, source: CommandSource): Boolean = runs(dispatcher, input, source)

    private fun runs(dispatcher: CommandDispatcher<CommandSource>, input: String, source: CommandSource): Boolean {
        val parsed = dispatcher.parse(input, source)
        return !parsed.reader.canRead() && parsed.context.command != null
    }

    // What the client's tree holds after /eco <player>: the server sends only nodes the sender can use.
    private fun shown(source: CommandSource): Set<String> =
        dispatcher.root.getChild("eco").getChild("player").children.filter { it.canUse(source) }.map { it.name }.toSet()

    private fun source(vararg granted: String): CommandSource {
        val velocity = CommandSource::class.java.cast(
            Proxy.newProxyInstance(CommandSource::class.java.classLoader, arrayOf(CommandSource::class.java)) { self, method, args ->
                when (method.name) {
                    "equals" -> self === args?.get(0)
                    "hashCode" -> System.identityHashCode(self)
                    "toString" -> "fake velocity source"
                    else -> error("the test source cannot answer ${method.name}")
                }
            },
        )
        senders[velocity] = FakeCommandSource("User", permissions = granted.toSet())
        return velocity
    }
}
