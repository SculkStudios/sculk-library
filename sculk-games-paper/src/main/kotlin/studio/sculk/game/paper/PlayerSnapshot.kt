package studio.sculk.game.paper

import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerTeleportEvent
import org.bukkit.inventory.ItemStack
import org.bukkit.potion.PotionEffect
import studio.sculk.annotation.SculkExperimental
import java.util.concurrent.CompletableFuture

/** A part of a player's state a [PlayerSnapshot] saves and restores. */
@SculkExperimental
public enum class PlayerPart {
    /** Where they stand and which way they look. */
    LOCATION,

    /** Their game mode. */
    GAME_MODE,

    /** Every slot of their inventory, armour and off hand included, as copies. */
    INVENTORY,

    /** Their health, clamped to their maximum health when restored. */
    HEALTH,

    /** Their food level, saturation and exhaustion. */
    FOOD,

    /** Their experience level, progress and total. */
    EXPERIENCE,

    /** Their active potion effects; restoring clears every other effect. */
    EFFECTS,

    /** Whether they may fly and whether they are flying. */
    FLIGHT,

    /** Fire ticks, fall distance and remaining air. */
    STATUS,
    ;

    @SculkExperimental
    public companion object {
        /** Every part. */
        public val ALL: Set<PlayerPart> = entries.toSet()
    }
}

/**
 * What a player was like at one moment, limited to [parts], to put back later: the state a game takes
 * from a player on joining and returns on leaving. Items are copied when captured, so later changes to
 * the player's inventory never reach the snapshot.
 *
 * [capture], [restore] and [reset] touch the player, so they run on the thread that owns the player:
 * the main thread on Paper, the player's region on Folia and Canvas.
 */
@SculkExperimental
public class PlayerSnapshot private constructor(
    /** The parts saved; [restore] sets these and no others. */
    public val parts: Set<PlayerPart>,
    private val location: Location?,
    private val gameMode: GameMode?,
    private val inventory: Array<ItemStack?>?,
    private val health: Double?,
    private val food: Food?,
    private val experience: Experience?,
    private val effects: List<PotionEffect>?,
    private val flight: Flight?,
    private val status: Status?,
) {
    /** Where the player stood, or null when [PlayerPart.LOCATION] was not saved. */
    public val savedLocation: Location? get() = location?.clone()

    /**
     * Puts the saved parts back on [player], location last and through an asynchronous teleport, so
     * the player arrives with everything else already restored. Runs on [player]'s thread. Completes
     * with whether the player arrived, or with true at once when no location was saved. Do not call
     * it during the player's join event on Canvas, which refuses that teleport and every later one: wait a tick.
     */
    public fun restore(player: Player): CompletableFuture<Boolean> = restore(player, ::maxHealthOf, withLocation = true)

    internal fun restore(
        player: Player,
        maxHealth: (Player) -> Double = ::maxHealthOf,
        withLocation: Boolean = true,
    ): CompletableFuture<Boolean> {
        gameMode?.let(player::setGameMode)
        flight?.let {
            player.allowFlight = it.allowed
            player.isFlying = it.allowed && it.flying
        }
        inventory?.let { items -> player.inventory.contents = Array(items.size) { items[it]?.clone() } }
        health?.let { player.health = it.coerceIn(0.0, maxHealth(player)) }
        food?.let {
            player.foodLevel = it.level
            player.saturation = it.saturation
            player.exhaustion = it.exhaustion
        }
        experience?.let {
            player.level = it.level
            player.exp = it.progress
            player.totalExperience = it.total
        }
        effects?.let {
            player.clearActivePotionEffects()
            player.addPotionEffects(it)
        }
        status?.let {
            player.fireTicks = it.fireTicks
            player.fallDistance = it.fallDistance
            player.remainingAir = it.remainingAir
        }
        val target = location?.takeIf { withLocation } ?: return CompletableFuture.completedFuture(true)
        return player.teleportAsync(target.clone(), PlayerTeleportEvent.TeleportCause.PLUGIN)
    }

    override fun toString(): String = "PlayerSnapshot(${parts.joinToString()})"

    @SculkExperimental
    public companion object {
        /** Saves [parts] of [player]. Runs on [player]'s thread. */
        public fun capture(player: Player, parts: Set<PlayerPart> = PlayerPart.ALL): PlayerSnapshot = PlayerSnapshot(
            parts = parts.toSet(),
            location = if (PlayerPart.LOCATION in parts) player.location.clone() else null,
            gameMode = if (PlayerPart.GAME_MODE in parts) player.gameMode else null,
            inventory = if (PlayerPart.INVENTORY in parts) player.inventory.contents.map { it?.clone() }.toTypedArray() else null,
            health = if (PlayerPart.HEALTH in parts) player.health else null,
            food = if (PlayerPart.FOOD in parts) Food(player.foodLevel, player.saturation, player.exhaustion) else null,
            experience = if (PlayerPart.EXPERIENCE in parts) Experience(player.level, player.exp, player.totalExperience) else null,
            effects = if (PlayerPart.EFFECTS in parts) player.activePotionEffects.toList() else null,
            flight = if (PlayerPart.FLIGHT in parts) Flight(player.allowFlight, player.isFlying) else null,
            status = if (PlayerPart.STATUS in parts) Status(player.fireTicks, player.fallDistance, player.remainingAir) else null,
        )

        /**
         * Gives [player] a clean start in [parts]: an empty inventory, no effects, full health and food,
         * no experience, no flight, no fire, full air. Location and game mode are the game's to set and
         * are left alone. Runs on [player]'s thread.
         */
        public fun reset(player: Player, parts: Set<PlayerPart> = PlayerPart.ALL) {
            reset(player, parts, ::maxHealthOf)
        }

        internal fun reset(player: Player, parts: Set<PlayerPart>, maxHealth: (Player) -> Double) {
            if (PlayerPart.INVENTORY in parts) player.inventory.clear()
            if (PlayerPart.EFFECTS in parts) player.clearActivePotionEffects()
            if (PlayerPart.HEALTH in parts) player.health = maxHealth(player)
            if (PlayerPart.FOOD in parts) {
                player.foodLevel = FULL_FOOD
                player.saturation = FULL_SATURATION
                player.exhaustion = 0f
            }
            if (PlayerPart.EXPERIENCE in parts) {
                player.level = 0
                player.exp = 0f
                player.totalExperience = 0
            }
            if (PlayerPart.FLIGHT in parts) {
                player.isFlying = false
                player.allowFlight = false
            }
            if (PlayerPart.STATUS in parts) {
                player.fireTicks = 0
                player.fallDistance = 0f
                player.remainingAir = player.maximumAir
            }
        }

        private const val FULL_FOOD = 20
        private const val FULL_SATURATION = 5f
        private const val DEFAULT_MAX_HEALTH = 20.0

        // The attribute constants need the server's registry, which is why tests pass their own maximum.
        private fun maxHealthOf(player: Player): Double = player.getAttribute(Attribute.MAX_HEALTH)?.value ?: DEFAULT_MAX_HEALTH
    }

    private class Food(val level: Int, val saturation: Float, val exhaustion: Float)

    private class Experience(val level: Int, val progress: Float, val total: Int)

    private class Flight(val allowed: Boolean, val flying: Boolean)

    private class Status(val fireTicks: Int, val fallDistance: Float, val remainingAir: Int)
}
