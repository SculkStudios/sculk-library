package studio.sculk.game.paper

import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerTeleportEvent
import org.bukkit.persistence.PersistentDataType
import studio.sculk.game.GameParticipant
import studio.sculk.game.LeaveReason
import studio.sculk.game.ParticipantRole
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * What games change on each player and what puts it back. A game asks from whichever thread changed it;
 * the changes to one player run on the thread owning them, through [onOwner], one at a time and in the
 * order asked for, even when a later one is asked for on that thread while an earlier one still waits.
 */
internal class PlayerStates(
    private val settings: PaperGameSettings,
    private val returnKey: NamespacedKey,
    private val onOwner: (Player, () -> Unit) -> Unit,
    private val nextTick: (Player, () -> Unit) -> Unit,
    private val locate: (ReturnPoint) -> Location? = ReturnPoint::location,
    private val onFailure: (String, Throwable) -> Unit,
) {
    // steps and running are guarded by the lane itself; the rest is touched only by a running step.
    private class Lane {
        val steps = ArrayDeque<Lane.(Player) -> Unit>()
        var running = false

        /** Whose game the player's state belongs to now, from being captured until it is restored. */
        var applied: GameParticipant? = null
        var original: PlayerSnapshot? = null

        /** What a disconnected player was like in the game, given back when they return; their own state is on them until then. */
        var away: PlayerSnapshot? = null

        /** Identifies the teleport asked for last, so one the server has put off never follows a newer one. */
        var heading: Any? = null

        /** Identifies the return point last written or followed, so a late arrival never clears a newer one. */
        var returning: Any? = null
    }

    private val lanes = ConcurrentHashMap<UUID, Lane>()
    private val quitting = ConcurrentHashMap.newKeySet<UUID>()
    private val loggingIn = ConcurrentHashMap.newKeySet<UUID>()

    /** [player]'s join event begins on a server that cannot teleport them during it, so until their next tick none is tried. */
    fun loggingIn(player: Player) {
        loggingIn += player.uniqueId
        nextTick(player) { loggingIn -= player.uniqueId }
    }

    /** Saves [player] as they are and gives them the game's state, unless they left the game before this could run. */
    fun admitted(player: Player, participant: GameParticipant, arrival: () -> Location?) = step(player) { current ->
        if (participant.game.participant(participant.id) !== participant) return@step
        val snapshot = PlayerSnapshot.capture(current, settings.saved)
        original = snapshot
        applied = participant
        snapshot.savedLocation?.let { location -> oweReturn(current, location) }
        PlayerSnapshot.reset(current, settings.reset)
        place(current, participant, arrival)
    }

    fun roleChanged(player: Player, participant: GameParticipant, arrival: () -> Location?) = step(player) { current ->
        if (applied === participant) place(current, participant, arrival)
    }

    /**
     * Runs [change], which a game's handler asked for, while [player] has the state of [participant]'s game: after
     * they were admitted, and not at all once they left, went offline or got their own state back.
     */
    fun change(player: Player, participant: GameParticipant, change: () -> Unit) = step(player) {
        if (applied === participant && away == null && participant.isPresent) change()
    }

    /** Teleports [player] to [target] as [change] would. */
    fun teleport(player: Player, participant: GameParticipant, target: Location) = step(player) { current ->
        if (applied === participant && away == null && participant.isPresent) send(current, target)
    }

    /** Keeps the game's state for a return and puts the player's own back, so they are saved as they were. */
    fun disconnected(player: Player, participant: GameParticipant) = step(player) { current ->
        if (applied === participant) stepOut(current)
    }

    fun reconnected(player: Player, participant: GameParticipant) = step(player) { current ->
        if (applied !== participant) return@step
        val state = away ?: return@step
        away = null
        state.restore(current, withLocation = false)
        state.savedLocation?.let { send(current, it) }
    }

    /** Puts back what [admitted] saved; nothing when it never ran for [participant]. */
    fun released(player: Player, participant: GameParticipant, reason: LeaveReason) = step(player) { current ->
        val saved = original
        if (applied !== participant || saved == null) return@step
        applied = null
        original = null
        away = null
        heading = null
        // A player removed as they quit cannot be teleported; the return in their data sends them back on joining.
        val leaving = reason == LeaveReason.DISCONNECTED || current.uniqueId in quitting
        saved.restore(current, withLocation = false)
        val found = saved.savedLocation
        if (leaving || found == null) return@step
        val trip = returning
        val owed = storedReturn(current)?.let(locate)
        // The return stays until the player arrived there, so a teleport cut short by a stop still sends them back, and
        // so does one to where this game found them while an older return's world is not loaded.
        send(current, owed ?: found) { arrived -> if (arrived && owed != null) clearReturn(current, trip) }
    }

    /** Drops what is kept for [participant], who left the game while offline: their own state was put back as they went. */
    fun forget(participant: GameParticipant) {
        lanes.remove(participant.id)
    }

    /**
     * Sends [player], who is in no game, to where a game they were in found them. The return stays in
     * their data until they arrive: while its world is not loaded, or after a failed teleport, their
     * next join tries again.
     */
    fun sendBack(player: Player) = step(player) { current ->
        if (applied != null) return@step
        val point = storedReturn(current)
        if (point == null) {
            current.persistentDataContainer.remove(returnKey)
            return@step
        }
        val target = locate(point) ?: return@step
        val trip = Any()
        returning = trip
        send(current, target) { arrived -> if (arrived) clearReturn(current, trip) }
    }

    /**
     * Runs [leave], which takes the quitting [player] out of their game, and every change still waiting for
     * them, before the server saves them. On their thread, during their quit event: later nothing can run, so
     * they get their own state back even when their game is busy and hears of it only afterwards.
     */
    fun quit(player: Player, leave: () -> Unit) {
        val id = player.uniqueId
        quitting += id
        loggingIn -= id
        try {
            leave()
            lanes[id]?.let { lane ->
                synchronized(lane) { lane.steps.addLast { current -> if (applied != null) stepOut(current) } }
                run(lane, player)
            }
        } finally {
            quitting -= id
        }
        lanes.computeIfPresent(id) { _, lane ->
            synchronized(lane) { lane.takeUnless { it.applied == null && it.steps.isEmpty() && !it.running } }
        }
    }

    private fun step(player: Player, change: Lane.(Player) -> Unit) {
        val lane = lanes.compute(player.uniqueId) { _, existing ->
            (existing ?: Lane()).also { lane -> synchronized(lane) { lane.steps.addLast(change) } }
        } ?: return
        onOwner(player) { run(lane, player) }
    }

    // A step may fire events whose handlers ask for another change: it waits for the running one to finish.
    private fun run(lane: Lane, player: Player) {
        synchronized(lane) {
            if (lane.running) return
            lane.running = true
        }
        while (true) {
            val change = synchronized(lane) { lane.steps.removeFirstOrNull().also { if (it == null) lane.running = false } } ?: return
            try {
                lane.change(player)
            } catch (failure: Exception) {
                onFailure("A game could not change or restore ${player.name}.", failure)
            }
        }
    }

    /**
     * Teleports [player] and tells [settled] whether they arrived. While they are logging in none is tried: Canvas would
     * refuse it and from then on take them for being on their way. While they really are it throws, so the teleport is
     * tried again each tick, unless another one was asked for meanwhile.
     */
    private fun Lane.send(player: Player, target: Location, tries: Int = TELEPORT_TRIES, settled: (Boolean) -> Unit = {}) {
        val trip = Any()
        heading = trip
        val again = { nextTick(player) { step(player) { current -> if (heading === trip) send(current, target, tries - 1, settled) } } }
        if (player.uniqueId in loggingIn) return again()
        val going = try {
            player.teleportAsync(target.clone(), PlayerTeleportEvent.TeleportCause.PLUGIN)
        } catch (refused: IllegalStateException) {
            if (tries <= 1) throw refused
            return again()
        }
        going.thenAccept(settled)
    }

    private fun Lane.place(player: Player, participant: GameParticipant, arrival: () -> Location?) {
        val mode = if (participant.role == ParticipantRole.PLAYER) settings.playerMode else settings.spectatorMode
        mode?.let(player::setGameMode)
        if (player.uniqueId !in quitting) arrival()?.let { send(player, it) }
    }

    // Once: a second call would take the player's own state for the game's.
    private fun Lane.stepOut(player: Player) {
        if (away != null) return
        away = PlayerSnapshot.capture(player, settings.saved)
        original?.restore(player, withLocation = false)
    }

    // A return the player never arrived at stays theirs: [location] is then only where that left them, such as a lobby.
    private fun Lane.oweReturn(player: Player, location: Location) {
        returning = Any()
        if (storedReturn(player) != null) return
        val point = ReturnPoint.of(location) ?: return
        player.persistentDataContainer.set(returnKey, PersistentDataType.STRING, point.encode())
    }

    private fun storedReturn(player: Player): ReturnPoint? =
        player.persistentDataContainer.get(returnKey, PersistentDataType.STRING)?.let(ReturnPoint::decode)

    private fun clearReturn(player: Player, trip: Any?) = step(player) { current ->
        if (trip == null || returning !== trip) return@step
        returning = null
        current.persistentDataContainer.remove(returnKey)
    }

    private companion object {
        const val TELEPORT_TRIES = 100
    }
}
