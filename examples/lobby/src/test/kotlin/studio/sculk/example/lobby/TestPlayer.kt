package studio.sculk.example.lobby

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.entity.Player
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** A [Player] that answers its id and name and keeps the messages it is sent; the fakes read nothing else. */
class TestPlayer(val name: String) {
    val id: UUID = UUID.nameUUIDFromBytes(name.toByteArray())
    private val received = CopyOnWriteArrayList<Component>()

    val messages: List<String> get() = received.map(PlainTextComponentSerializer.plainText()::serialize)

    val player: Player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { self, method, args ->
        when (method.name) {
            "getUniqueId" -> id
            "getName" -> name
            "sendMessage" -> (args?.singleOrNull() as? Component)?.let(received::add).let { null }
            "equals" -> self === args?.firstOrNull()
            "hashCode" -> id.hashCode()
            "toString" -> name
            else -> null
        }
    } as Player
}
