package studio.sculk.testkit.paper

import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.ComponentLike
import org.bukkit.entity.Player
import org.bukkit.permissions.Permission
import studio.sculk.annotation.SculkExperimental
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A [Player] without a server, for fakes that only hand a player to handlers and read who it is, such as
 * `FakeMenu` and `FakePrompts`: it answers its [name] and [uniqueId], whether it has a permission among
 * [permissions], and records what it is sent in [messages] and [sounds]. Two fake players are equal when their
 * ids are.
 *
 * ```kotlin
 * val steve = FakePlayer("Steve", permissions = setOf("shop.buy"))
 * val shop = FakeMenu(shopMenu, ShopState(), steve.player)
 * shop.click(13)
 * assertEquals(1, steve.messages.size)
 * ```
 *
 * It refuses what it cannot model: any other method of [Player], such as its location, inventory or world,
 * throws [UnsupportedOperationException] naming the method; test that code on a server. Thread-safe.
 */
@SculkExperimental
public class FakePlayer(
    public val name: String = "Steve",
    public val uniqueId: UUID = UUID.nameUUIDFromBytes("FakePlayer:$name".toByteArray()),
    public val permissions: Set<String> = emptySet(),
) {
    private val sent = CopyOnWriteArrayList<Component>()
    private val played = CopyOnWriteArrayList<Sound>()

    /** The messages the player was sent, oldest first; plain strings arrive as text components. */
    public val messages: List<Component> get() = sent.toList()

    /** The Adventure sounds played to the player, oldest first. */
    public val sounds: List<Sound> get() = played.toList()

    /** The player to hand to code under test. */
    public val player: Player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java), Handler()) as Player

    override fun toString(): String = "FakePlayer($name)"

    private inner class Handler : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            val arguments = args.orEmpty()
            return when (method.name) {
                "getUniqueId" -> uniqueId
                "getName" -> name
                "hashCode" -> uniqueId.hashCode()
                "equals" -> (arguments.firstOrNull() as? Player)?.uniqueId == uniqueId
                "toString" -> this@FakePlayer.toString()
                "isOnline", "isValid" -> true
                "isOp" -> false
                "hasPermission", "isPermissionSet" -> node(arguments.first()) in permissions
                "sendMessage", "sendRichMessage", "sendPlainMessage" -> record(arguments)
                "playSound" -> sound(method, arguments)
                else -> throw UnsupportedOperationException("FakePlayer cannot model Player.${method.name}; test this on a server")
            }
        }

        private fun node(permission: Any?): String = when (permission) {
            is Permission -> permission.name
            else -> permission.toString()
        }

        // Adventure's sendMessage overloads carry the message last or second; any component or string among the arguments is it.
        private fun record(arguments: Array<out Any?>) {
            arguments.forEach { argument ->
                when (argument) {
                    is ComponentLike -> sent += argument.asComponent()
                    is String -> sent += Component.text(argument)
                    is Array<*> -> argument.filterIsInstance<String>().forEach { sent += Component.text(it) }
                }
            }
        }

        private fun sound(method: Method, arguments: Array<out Any?>) {
            val sound = arguments.firstOrNull() as? Sound
                ?: throw UnsupportedOperationException("FakePlayer records Adventure sounds only, not this Player.${method.name} overload")
            played += sound
        }
    }
}
