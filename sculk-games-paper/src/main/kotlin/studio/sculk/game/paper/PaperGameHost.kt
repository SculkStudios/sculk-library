@file:OptIn(SculkInternal::class)

package studio.sculk.game.paper

import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityEvent
import org.bukkit.event.inventory.InventoryEvent
import org.bukkit.event.player.PlayerEvent
import studio.sculk.annotation.SculkInternal
import studio.sculk.event.SculkEvents
import studio.sculk.event.node
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.game.CountdownFrame
import studio.sculk.game.Game
import studio.sculk.game.GameHost
import studio.sculk.game.GameParticipant
import studio.sculk.game.LeaveReason
import studio.sculk.paper.PaperRuntime
import studio.sculk.presentation.BossBars
import studio.sculk.presentation.Huds
import studio.sculk.world.WorldKeys
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

// Called under a game's lock from whichever thread changed the game, so it never waits: every touch of a player
// is handed to that player's thread, and runs inline when this already is it, as during their quit event.
internal class PaperGameHost(private val runtime: PaperRuntime, private val settings: PaperGameSettings) : GameHost {
    private val tasks = runtime.ownerTasks
    private val huds by lazy { Huds(runtime) }
    private val bars = CountdownBars(settings.countdown) { BossBars(runtime) }
    private val states = PlayerStates(
        settings,
        NamespacedKey(runtime.plugin, "game_return"),
        onOwner = { player, change -> tasks.onEntity(player) { change() } },
        nextTick = { player, change -> tasks.onEntity(player, delayTicks = 1) { change() } },
        onFailure = { message, failure -> runtime.log.error(message, failure) },
    )
    private val announced = ConcurrentHashMap<Game<*>, Int>()

    override fun admitted(game: Game<*>, participant: GameParticipant) {
        val player = Bukkit.getPlayer(participant.id) ?: return
        states.admitted(player, participant) { arrivalOf(game, participant) }
        bars.add(game, player)
    }

    override fun released(game: Game<*>, participant: GameParticipant, reason: LeaveReason) {
        val player = Bukkit.getPlayer(participant.id) ?: return states.forget(participant)
        bars.remove(game, player)
        states.released(player, participant, reason)
    }

    override fun roleChanged(game: Game<*>, participant: GameParticipant) {
        val player = Bukkit.getPlayer(participant.id) ?: return
        states.roleChanged(player, participant) { arrivalOf(game, participant) }
    }

    // During the quit event, so a server that stops before they return saves them as they were.
    override fun disconnected(game: Game<*>, participant: GameParticipant) {
        val player = Bukkit.getPlayer(participant.id) ?: return
        bars.remove(game, player)
        states.disconnected(player, participant)
    }

    override fun reconnected(game: Game<*>, participant: GameParticipant) {
        val player = Bukkit.getPlayer(participant.id) ?: return
        states.reconnected(player, participant)
        bars.add(game, player)
    }

    override fun countdown(game: Game<*>, frame: CountdownFrame?) {
        val display = settings.countdown
        if (frame == null) {
            announced.remove(game)
            bars.end(game)
            return
        }
        val label = frame.label.ifBlank { display.defaultLabel }
        val values = mapOf("label" to label, "seconds" to frame.seconds, "needed" to frame.playersNeeded)
        if (display.bossBar) bars.show(game, frame, values) { onlineOf(game) }
        if (!frame.paused && frame.seconds in display.announce && announced.put(game, frame.seconds) != frame.seconds) {
            onlineOf(game).forEach { player ->
                huds.title(player, display.title, display.subtitle, values)
                display.sound?.let { sound -> tasks.onEntity(player) { player.playSound(sound) } }
            }
        }
    }

    override fun events(game: Game<*>, scope: SculkScope): SculkEvents =
        runtime.events.node(scope) { event -> subjectOf(event)?.let(game::participant) != null }

    /** Runs [change] on [player]'s thread while they are [participant], in order with what the game itself changes on them. */
    fun change(player: Player, participant: GameParticipant, change: () -> Unit) = states.change(player, participant, change)

    /** [player]'s join event begins, during which this server cannot teleport them. */
    fun loggingIn(player: Player) = states.loggingIn(player)

    /** Teleports [player] to [target] while they are [participant], in order with what the game itself changes on them. */
    fun teleport(player: Player, participant: GameParticipant, target: Location) = states.teleport(player, participant, target)

    /** Sends [player], who is in no game, back to where a game they were in found them. */
    fun sendBack(player: Player) = states.sendBack(player)

    /** Runs [leave] for the quitting [player] and finishes what games still had to change on them. During their quit event. */
    fun quit(player: Player, leave: () -> Unit) = states.quit(player, leave)

    private fun arrivalOf(game: Game<*>, participant: GameParticipant): Location? = (game.venue as? Arena)?.arrival(participant)

    private fun onlineOf(game: Game<*>): List<Player> = game.participants.filter { it.isConnected }.mapNotNull { Bukkit.getPlayer(it.id) }
}

/** Who an event is about, for the game handlers of that participant. */
internal fun subjectOf(event: Any): UUID? = when (event) {
    is PlayerEvent -> event.player.uniqueId
    is EntityEvent -> event.entity.uniqueId
    is InventoryEvent -> event.view.player.uniqueId
    is BlockBreakEvent -> event.player.uniqueId
    is BlockPlaceEvent -> event.player.uniqueId
    else -> null
}

/** Where a game found a player, kept in their data as text until they are sent back. */
internal data class ReturnPoint(val world: WorldKey, val x: Double, val y: Double, val z: Double, val yaw: Float, val pitch: Float) {
    fun encode(): String = listOf(world.value, x, y, z, yaw, pitch).joinToString(SEPARATOR)

    fun location(): Location? = WorldKeys.world(world)?.let { Location(it, x, y, z, yaw, pitch) }

    companion object {
        private const val SEPARATOR = "|"
        private const val FIELDS = 6

        fun of(location: Location): ReturnPoint? = location.world?.let { world ->
            ReturnPoint(WorldKeys.of(world), location.x, location.y, location.z, location.yaw, location.pitch)
        }

        fun decode(text: String): ReturnPoint? {
            val parts = text.split(SEPARATOR)
            if (parts.size != FIELDS) return null
            return ReturnPoint(
                WorldKey(parts[0]),
                parts[1].toDoubleOrNull() ?: return null,
                parts[2].toDoubleOrNull() ?: return null,
                parts[3].toDoubleOrNull() ?: return null,
                parts[4].toFloatOrNull() ?: return null,
                parts[5].toFloatOrNull() ?: return null,
            )
        }
    }
}
