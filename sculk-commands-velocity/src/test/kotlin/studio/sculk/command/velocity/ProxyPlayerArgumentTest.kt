package studio.sculk.command.velocity

import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.ProxyServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.command.Suggestions
import studio.sculk.getOrNull
import studio.sculk.text.Text
import java.lang.reflect.Proxy
import java.util.Optional

class ProxyPlayerArgumentTest {
    private val alex = player("Alex")
    private val vanished = player("Admin")
    private val server = fake(ProxyServer::class.java) { name, args ->
        when (name) {
            "getAllPlayers" -> listOf(alex, vanished)
            "getPlayer" -> Optional.ofNullable(listOf(alex, vanished).firstOrNull { it.username == args?.get(0) })
            else -> null
        }
    }
    private val sender = VelocityCommandSource(alex, server)

    @Test
    fun `a player the filter hides is neither suggested nor accepted`() {
        val argument = proxyPlayerArgument { _, player -> player !== vanished }
        val suggestions = Suggestions.of(sender, "A", "msg A", Text.DEFAULT)
        argument.suggest(suggestions)
        assertEquals(listOf("Alex"), suggestions.offered.map { it.text })
        assertTrue(argument.parse("Admin", sender) is SculkFailure)
        assertEquals(alex, argument.parse("Alex", sender).getOrNull())
    }

    private fun player(name: String): Player = fake(Player::class.java) { method, _ -> if (method == "getUsername") name else null }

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
