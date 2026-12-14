package studio.sculk.command.paper

import com.mojang.brigadier.CommandDispatcher
import io.papermc.paper.command.brigadier.CommandSourceStack
import kotlinx.coroutines.runBlocking
import org.bukkit.command.CommandSender
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.command.command
import java.lang.reflect.Proxy
import java.util.UUID

@OptIn(SculkExperimental::class)
class OfflinePlayerTest {
    private val steve = KnownPlayer(UUID.randomUUID(), "Steve")
    private val alex = KnownPlayer(UUID.randomUUID(), "Alex")
    private val notch = KnownPlayer(UUID.randomUUID(), "Notch")

    private var serverReads = 0
    private val server = object : ServerPlayers {
        override fun find(name: String): KnownPlayer? {
            serverReads++
            return listOf(steve, alex).firstOrNull { it.name.equals(name, ignoreCase = true) }
        }

        override fun onlineNames(sender: CommandSender?): List<String> = listOf("Steve", "Sam")
    }

    private val lookups = mutableListOf<String>()
    private val lookup = object : PlayerLookup {
        override suspend fun find(name: String): KnownPlayer? {
            lookups += name
            return notch.takeIf { it.name.equals(name, ignoreCase = true) }
        }

        override fun suggest(prefix: String, limit: Int): List<String> =
            listOf("Notch", "Nora", "Ned").filter { it.startsWith(prefix, ignoreCase = true) }.take(limit)
    }

    private val sender = fake(CommandSender::class.java) { null }
    private val stack = fake(CommandSourceStack::class.java) { name -> if (name == "getSender") sender else null }

    private fun dispatcher(argument: OfflinePlayerArgument, decisions: MutableList<Boolean> = mutableListOf()) =
        CommandDispatcher<CommandSourceStack>().apply {
            val spec = command("points") {
                argument("target", argument)
                executes {}
            }
            root.addChild(
                PaperTreeCompiler { _, path, context ->
                    decisions += resolvesOffThread(path.single().node, context)
                    1
                }.compile(spec),
            )
        }

    private fun <T> fake(type: Class<T>, answer: (String) -> Any?): T = type.cast(
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
            answer(method.name) ?: if (method.returnType == Boolean::class.javaPrimitiveType) false else null
        },
    )

    @Test
    fun `typing a name never reads the server's players or calls the lookup`() {
        val argument = OfflinePlayerArgument(lookup, 50, server)
        val commands = dispatcher(argument)
        commands.parse("points Nobody", stack)
        commands.parse("points Steve", stack)
        assertEquals(0, serverReads)
        assertEquals(emptyList<String>(), lookups)
    }

    @Test
    fun `an online or cached name resolves on the sender's thread and an unknown one waits for the lookup off it`() {
        val decisions = mutableListOf<Boolean>()
        val commands = dispatcher(OfflinePlayerArgument(lookup, 50, server), decisions)
        commands.execute("points steve", stack)
        commands.execute("points Notch", stack)
        assertEquals(listOf(false, true), decisions)
    }

    @Test
    fun `without a lookup every name resolves on the sender's thread`() {
        val decisions = mutableListOf<Boolean>()
        dispatcher(OfflinePlayerArgument(null, 50, server), decisions).execute("points Notch", stack)
        assertEquals(listOf(false), decisions)
    }

    @Test
    fun `a name resolves from the server first and the lookup only when the server does not know it`() = runBlocking {
        val argument = OfflinePlayerArgument(lookup, 50, server)
        assertEquals(alex, argument.resolve("ALEX"))
        assertEquals(notch, argument.resolve("notch"))
        assertNull(argument.resolve("Nobody"))
        assertEquals(listOf("notch", "Nobody"), lookups)
    }

    @Test
    fun `a name nobody knows is refused saying what was expected`() {
        val refused = OfflinePlayerArgument(null, 50, server).parse("Nobody", PaperCommandSource(stack))
        val failure = assertInstanceOf(SculkFailure.InvalidInput::class.java, refused)
        assertEquals("a player who has joined this server", failure.expected)
    }

    @Test
    fun `suggestions offer online players before the lookup's names and stop at the limit`() {
        val commands = dispatcher(OfflinePlayerArgument(lookup, 3, server))
        val all = commands.getCompletionSuggestions(commands.parse("points ", stack)).join().list.map { it.text }
        assertEquals(setOf("Sam", "Steve", "Notch"), all.toSet())
        assertEquals(3, all.size)

        val typed = commands.getCompletionSuggestions(commands.parse("points no", stack)).join().list.map { it.text }
        assertEquals(listOf("Nora", "Notch"), typed)
    }
}
