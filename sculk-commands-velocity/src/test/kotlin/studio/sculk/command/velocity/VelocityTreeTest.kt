package studio.sculk.command.velocity

import com.mojang.brigadier.CommandDispatcher
import com.velocitypowered.api.command.CommandSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.command.command
import studio.sculk.testkit.FakeCommandSource
import java.lang.reflect.Proxy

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
