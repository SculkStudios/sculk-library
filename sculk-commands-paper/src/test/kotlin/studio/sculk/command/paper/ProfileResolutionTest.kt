package studio.sculk.command.paper

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.StringArgumentType
import io.papermc.paper.command.brigadier.CommandSourceStack
import org.bukkit.command.CommandSender
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.command.ArgumentShape
import studio.sculk.command.command
import java.lang.reflect.Proxy

class ProfileResolutionTest {
    // Stands in for playerProfiles, whose native type needs a server: same flag, a plain string underneath.
    private val profiles =
        PaperArgument(StringArgumentType.greedyString(), "player names", ArgumentShape.GREEDY, { text: String, _ -> text }, true)
    private val decisions = mutableListOf<Boolean>()

    private val dispatcher = CommandDispatcher<CommandSourceStack>().apply {
        val spec = command("pay") {
            argument("target", profiles)
            executes {}
        }
        root.addChild(
            PaperTreeCompiler { _, path, context ->
                decisions += resolvesOffThread(path.single().node, context)
                1
            }.compile(spec),
        )
    }

    private val sender = fake(CommandSender::class.java) { null }
    private val stack = fake(CommandSourceStack::class.java) { name -> if (name == "getSender") sender else null }

    private fun <T> fake(type: Class<T>, answer: (String) -> Any?): T = type.cast(
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
            answer(method.name) ?: if (method.returnType == Boolean::class.javaPrimitiveType) false else null
        },
    )

    @Test
    fun `a written player name resolves off the sender's thread and a selector on it`() {
        dispatcher.execute("pay Notch", stack)
        dispatcher.execute("pay @a", stack)
        assertEquals(listOf(true, false), decisions)
    }
}
