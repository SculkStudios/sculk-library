package studio.sculk.command.paper

import io.papermc.paper.command.brigadier.CommandSourceStack
import org.bukkit.command.CommandSender
import org.bukkit.command.ConsoleCommandSender
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.command.SenderKind
import java.lang.reflect.Proxy

class PaperCommandSourceTest {
    @OptIn(SculkExperimental::class)
    @Test
    fun `a sender Paper does not describe is never taken for the console`() {
        assertEquals(SenderKind.OTHER, PaperCommandSource(stack(fake(CommandSender::class.java))).kind)
        assertEquals(SenderKind.CONSOLE, PaperCommandSource(stack(fake(ConsoleCommandSender::class.java))).kind)
    }

    @Test
    fun `an argument parsed with a 26-4 parse context reads the sender it was made from`() {
        val stack = stack(fake(ConsoleCommandSender::class.java))
        assertSame(stack, commandSourceOf(stack))
        assertSame(stack, commandSourceOf(ParseContextShape(stack)))
        assertNull(commandSourceOf(ParseContextShape(null)))
        assertNull(commandSourceOf(Any()))
    }

    /** The shape of Minecraft 26.4's `ParseContext.Simple`, which Paper passes to an argument type as its source. */
    class ParseContextShape(private val stack: CommandSourceStack?) {
        fun legacyCommandSourceStack(): CommandSourceStack? = stack
    }

    private fun stack(sender: CommandSender): CommandSourceStack = fake(CommandSourceStack::class.java) { name ->
        when (name) {
            "getSender" -> sender
            else -> null
        }
    }

    private fun <T> fake(type: Class<T>, answer: (String) -> Any? = { null }): T = type.cast(
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args ->
            when (method.name) {
                "equals" -> self === args?.get(0)
                "hashCode" -> System.identityHashCode(self)
                "toString" -> "fake ${type.simpleName}"
                else -> answer(method.name)
            }
        },
    )
}
