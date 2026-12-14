@file:OptIn(SculkInternal::class)

package studio.sculk.game.paper

import net.kyori.adventure.bossbar.BossBar
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.block.BlockPlaceEvent
import org.bukkit.event.entity.EntityEvent
import org.bukkit.event.inventory.InventoryEvent
import org.bukkit.event.player.PlayerEvent
import org.bukkit.event.player.PlayerTeleportEvent
import org.bukkit.persistence.PersistentDataType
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
import studio.sculk.game.ParticipantRole
import studio.sculk.paper.PaperRuntime
import studio.sculk.presentation.Huds
import studio.sculk.text.Text
import studio.sculk.world.WorldKeys
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

// Called under a game's lock from whichever thread changed the game; every touch of a player is handed
// to that player's thread, and runs inline when this already is it, as during their quit event.
internal class PaperGameHost(private val runtime: PaperRuntime, private val settings: PaperGameSettings) : GameHost {
    private val tasks = runtime.ownerTasks
    private val huds by lazy { Huds(runtime) }
    private val returnKey = NamespacedKey(runtime.plugin, "game_return")

    // What each participant was like before joining, kept until they are released.
    private val originals = ConcurrentHashMap<UUID, PlayerSnapshot>()

    // What a disconnected player was like in the game, given back when they return.
    private val away = ConcurrentHashMap<UUID, PlayerSnapshot>()
    private val bars = ConcurrentHashMap<Game<*>, BossBar>()
    private val announced = ConcurrentHashMap<Game<*>, Int>()

    override fun admitted(game: Game<*>, participant: GameParticipant) {
        val player = Bukkit.getPlayer(participant.id) ?: return
        tasks.onEntity(player) {
            val snapshot = originals.computeIfAbsent(participant.id) { PlayerSnapshot.capture(player, settings.saved) }
            snapshot.savedLocation?.let { location -> writeReturn(player, location) }
            PlayerSnapshot.reset(player, settings.reset)
            modeOf(participant)?.let(player::setGameMode)
            (game.venue as? Arena)?.let { arena -> arena.arrival(participant)?.let { teleport(player, it) } }
            bars[game]?.let(player::showBossBar)
        }
    }

    override fun released(game: Game<*>, participant: GameParticipant, reason: LeaveReason) {
        val original = originals.remove(participant.id)
        away.remove(participant.id)
        val player = Bukkit.getPlayer(participant.id) ?: return
        val bar = bars[game]
        tasks.onEntity(player) {
            bar?.let(player::hideBossBar)
            // A player removed as they quit cannot be teleported; the return in their data sends them back on joining.
            val quitting = reason == LeaveReason.DISCONNECTED
            val restored = original?.restore(player, withLocation = !quitting) ?: return@onEntity
            // The return stays until the player arrived, so a teleport cut short by a stop still sends them back.
            if (!quitting) restored.thenAccept { arrived -> if (arrived) tasks.onEntity(player) { clearReturn(player) } }
        }
    }

    override fun roleChanged(game: Game<*>, participant: GameParticipant) {
        val player = Bukkit.getPlayer(participant.id) ?: return
        tasks.onEntity(player) {
            modeOf(participant)?.let(player::setGameMode)
            (game.venue as? Arena)?.let { arena -> arena.arrival(participant)?.let { teleport(player, it) } }
        }
    }

    // During the quit event: keep the game's state for a return and put the player's own back, so a
    // server that stops before they return saves them as they were.
    override fun disconnected(game: Game<*>, participant: GameParticipant) {
        val player = Bukkit.getPlayer(participant.id) ?: return
        val bar = bars[game]
        tasks.onEntity(player) {
            away[participant.id] = PlayerSnapshot.capture(player, settings.saved)
            originals[participant.id]?.restore(player, withLocation = false)
            bar?.let(player::hideBossBar)
        }
    }

    override fun reconnected(game: Game<*>, participant: GameParticipant) {
        val player = Bukkit.getPlayer(participant.id) ?: return
        tasks.onEntity(player) {
            away.remove(participant.id)?.restore(player)
            bars[game]?.let(player::showBossBar)
        }
    }

    override fun countdown(game: Game<*>, frame: CountdownFrame?) {
        val display = settings.countdown
        if (frame == null) {
            announced.remove(game)
            bars.remove(game)?.let { bar -> onlineOf(game).forEach { player -> tasks.onEntity(player) { player.hideBossBar(bar) } } }
            return
        }
        val label = frame.label.ifBlank { display.defaultLabel }
        val values = mapOf("label" to label, "seconds" to frame.seconds, "needed" to frame.playersNeeded)
        if (display.bossBar) showBar(game, frame, values)
        if (!frame.paused && frame.seconds in display.announce && announced.put(game, frame.seconds) != frame.seconds) {
            onlineOf(game).forEach { player ->
                huds.title(player, display.title, display.subtitle, values)
                display.sound?.let { sound -> tasks.onEntity(player) { player.playSound(sound) } }
            }
        }
    }

    override fun events(game: Game<*>, scope: SculkScope): SculkEvents =
        runtime.events.node(scope) { event -> subjectOf(event)?.let(game::participant) != null }

    /** Sends [player], who is in no game, back to where a game they were in found them. On their thread. */
    fun sendBack(player: Player) {
        tasks.onEntity(player) {
            val stored = player.persistentDataContainer.get(returnKey, PersistentDataType.STRING) ?: return@onEntity
            player.persistentDataContainer.remove(returnKey)
            ReturnPoint.decode(stored)?.let { point -> point.location()?.let { teleport(player, it) } }
        }
    }

    // A boss bar's viewers are sent its changes from the thread making them; Paper's bars allow any thread.
    private fun showBar(game: Game<*>, frame: CountdownFrame, values: Map<String, Any>) {
        val display = settings.countdown
        val name = Text.DEFAULT.render(if (frame.paused) display.paused else display.running, values)
        val color = if (frame.paused) display.bossBarPausedColor else display.bossBarColor
        val progress = frame.progress.coerceIn(0f, 1f)
        val existing = bars[game]
        if (existing != null) {
            existing.name(name).progress(progress).color(color)
            return
        }
        val bar = BossBar.bossBar(name, progress, color, BossBar.Overlay.PROGRESS)
        bars[game] = bar
        onlineOf(game).forEach { player -> tasks.onEntity(player) { player.showBossBar(bar) } }
    }

    private fun modeOf(participant: GameParticipant) =
        if (participant.role == ParticipantRole.PLAYER) settings.playerMode else settings.spectatorMode

    private fun onlineOf(game: Game<*>): List<Player> = game.participants.filter { it.isConnected }.mapNotNull { Bukkit.getPlayer(it.id) }

    private fun teleport(player: Player, location: Location) {
        player.teleportAsync(location, PlayerTeleportEvent.TeleportCause.PLUGIN)
    }

    private fun writeReturn(player: Player, location: Location) {
        val point = ReturnPoint.of(location) ?: return
        player.persistentDataContainer.set(returnKey, PersistentDataType.STRING, point.encode())
    }

    private fun clearReturn(player: Player) {
        player.persistentDataContainer.remove(returnKey)
    }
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
