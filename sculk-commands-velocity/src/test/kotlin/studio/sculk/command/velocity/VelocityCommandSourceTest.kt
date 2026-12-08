package studio.sculk.command.velocity

import com.velocitypowered.api.command.CommandSource
import com.velocitypowered.api.proxy.ConsoleCommandSource
import com.velocitypowered.api.proxy.ProxyServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.command.SenderKind
import java.lang.reflect.Proxy

class VelocityCommandSourceTest {
    private val proxy = fake(ProxyServer::class.java)

    @OptIn(SculkExperimental::class)
    @Test
    fun `a source that is neither a player nor the console is never taken for the console`() {
        assertEquals(SenderKind.OTHER, VelocityCommandSource(fake(CommandSource::class.java), proxy).kind)
        assertEquals(SenderKind.CONSOLE, VelocityCommandSource(fake(ConsoleCommandSource::class.java), proxy).kind)
    }

    private fun <T> fake(type: Class<T>): T = type.cast(
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args ->
            when (method.name) {
                "equals" -> self === args?.get(0)
                "hashCode" -> System.identityHashCode(self)
                "toString" -> "fake ${type.simpleName}"
                else -> null
            }
        },
    )
}
