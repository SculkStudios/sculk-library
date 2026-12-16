package studio.sculk.game.paper

import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import org.bukkit.inventory.PlayerInventory
import org.bukkit.persistence.PersistentDataContainer
import org.bukkit.potion.PotionEffect
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** A player's state as plain fields, and a [Player] proxy reading and writing them; anything else throws. */
class PlayerState(val name: String = "Alice") {
    val id: UUID = UUID.nameUUIDFromBytes(name.toByteArray())
    var location = Location(null, 1.0, 64.0, 2.0, 90f, 10f)
    var gameMode = GameMode.SURVIVAL
    var contents: Array<ItemStack?> = arrayOfNulls(41)
    var health = 20.0
    var foodLevel = 20
    var saturation = 5f
    var exhaustion = 0f
    var level = 0
    var exp = 0f
    var totalExperience = 0
    val effects = mutableListOf<PotionEffect>()
    var effectsCleared = 0
    var allowFlight = false
    var flying = false
    var fireTicks = 0
    var fallDistance = 0f
    var remainingAir = 300
    val teleports = mutableListOf<Location>()

    /** What each teleport answers; arrived at once unless a test says otherwise. */
    var teleportResult: () -> CompletableFuture<Boolean> = { CompletableFuture.completedFuture(true) }

    /** Runs while the player's game mode changes, where a server fires its event. */
    var onGameMode: () -> Unit = {}

    val data = mutableMapOf<NamespacedKey, Any?>()

    private val container: PersistentDataContainer = proxy(PersistentDataContainer::class.java) { method, args ->
        when (method) {
            "get" -> data[args[0]]
            "set" -> set { data[args[0] as NamespacedKey] = args[2] }
            "remove" -> set { data.remove(args[0]) }
            else -> unsupported(method)
        }
    }

    val inventory: PlayerInventory = proxy(PlayerInventory::class.java) { method, args ->
        when (method) {
            "getContents" -> contents.copyOf()

            "setContents" -> {
                @Suppress("UNCHECKED_CAST")
                contents = (args[0] as Array<ItemStack?>).copyOf()
                null
            }

            "clear" -> {
                contents = arrayOfNulls(contents.size)
                null
            }

            else -> unsupported(method)
        }
    }

    val player: Player = proxy(Player::class.java) { method, args ->
        when (method) {
            "getUniqueId" -> id

            "getName" -> name

            "getLocation" -> location.clone()

            "getGameMode" -> gameMode

            "setGameMode" -> set {
                gameMode = args[0] as GameMode
                onGameMode()
            }

            "getPersistentDataContainer" -> container

            "getInventory" -> inventory

            "getHealth" -> health

            "setHealth" -> set { health = args[0] as Double }

            "getFoodLevel" -> foodLevel

            "setFoodLevel" -> set { foodLevel = args[0] as Int }

            "getSaturation" -> saturation

            "setSaturation" -> set { saturation = args[0] as Float }

            "getExhaustion" -> exhaustion

            "setExhaustion" -> set { exhaustion = args[0] as Float }

            "getLevel" -> level

            "setLevel" -> set { level = args[0] as Int }

            "getExp" -> exp

            "setExp" -> set { exp = args[0] as Float }

            "getTotalExperience" -> totalExperience

            "setTotalExperience" -> set { totalExperience = args[0] as Int }

            "getActivePotionEffects" -> effects.toList()

            "clearActivePotionEffects" -> clearEffects()

            "addPotionEffects" -> addEffects(args[0])

            "getAllowFlight" -> allowFlight

            "setAllowFlight" -> set { allowFlight = args[0] as Boolean }

            "isFlying" -> flying

            "setFlying" -> set { flying = args[0] as Boolean }

            "getFireTicks" -> fireTicks

            "setFireTicks" -> set { fireTicks = args[0] as Int }

            "getFallDistance" -> fallDistance

            "setFallDistance" -> set { fallDistance = args[0] as Float }

            "getRemainingAir" -> remainingAir

            "setRemainingAir" -> set { remainingAir = args[0] as Int }

            "getMaximumAir" -> MAX_AIR

            "teleportAsync" -> teleport(args[0] as Location)

            "hashCode" -> id.hashCode()

            "equals" -> (args[0] as? Player)?.uniqueId == id

            "toString" -> "Player($name)"

            else -> unsupported(method)
        }
    }

    private fun clearEffects(): Boolean {
        effectsCleared++
        val had = effects.isNotEmpty()
        effects.clear()
        return had
    }

    private fun addEffects(added: Any?): Boolean {
        @Suppress("UNCHECKED_CAST")
        effects += added as Collection<PotionEffect>
        return true
    }

    private fun teleport(to: Location): CompletableFuture<Boolean> {
        teleports += to
        return teleportResult()
    }

    private inline fun set(change: () -> Unit): Any? {
        change()
        return null
    }

    companion object {
        const val MAX_AIR = 300
    }
}

internal fun <T> proxy(type: Class<T>, answer: (String, Array<out Any?>) -> Any?): T =
    type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args -> answer(method.name, args ?: emptyArray()) })

internal fun unsupported(method: String): Nothing = throw UnsupportedOperationException("The fake player does not model $method.")
