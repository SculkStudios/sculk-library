@file:OptIn(SculkExperimental::class)

package studio.sculk.paper

import kotlinx.coroutines.Job
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerJoinEvent
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.EventPriority
import studio.sculk.event.SculkEvents
import studio.sculk.event.listen
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.execution.toTicks
import studio.sculk.task.repeating
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration

/**
 * Runs [action] every [periodTicks] on the thread owning [entity], wherever it moves, first after
 * [initialDelayTicks]. It ends by itself when the entity is removed or the player quits; cancel the
 * job or close the scope to end it earlier. A run that throws is reported and the schedule continues.
 *
 * ```kotlin
 * sculk.scope.repeating(player, periodTicks = 20) { player.sendActionBar(status(player)) }
 * ```
 */
@SculkExperimental
public fun SculkScope.repeating(entity: Entity, periodTicks: Int, initialDelayTicks: Int = 1, action: suspend () -> Unit): Job =
    repeating(entity.ref, periodTicks, initialDelayTicks, action)

/** The entity-bound [repeating] with spans rounded up to whole ticks, at least one. */
@SculkExperimental
public fun SculkScope.repeating(entity: Entity, every: Duration, initialDelay: Duration = Duration.ZERO, action: suspend () -> Unit): Job =
    repeating(entity.ref, every, initialDelay, action)

/**
 * Runs [action] for every online player every [periodTicks], each on that player's own thread, so it
 * may touch the player and the world around them on Folia and Canvas as on Paper. Players online now
 * start within one period, and each player who joins later from their join; a player's runs stop when
 * they quit. Players are spread over the period rather than all run on one tick.
 *
 * A run that throws is reported and that player's schedule continues. Closing the returned handle, or
 * [scope], stops it for everyone. Callable from any thread.
 *
 * ```kotlin
 * sculk.everyPlayer(periodTicks = 20) { player -> player.sendActionBar(status(player)) }
 * ```
 */
@SculkExperimental
public fun PaperRuntime.everyPlayer(periodTicks: Int, scope: SculkScope = this.scope, action: suspend (Player) -> Unit): SculkHandle {
    val loop = PlayerLoop(scope, events, periodTicks, action)
    // Read on the global thread, where Paper's online list is safe to iterate.
    scope.launch(scope.execution.dispatcher(ExecutionContext.Global)) { loop.startAll(plugin.server.onlinePlayers.toList()) }
    return loop.handle
}

/** [everyPlayer] with the period rounded up to whole ticks, at least one: `sculk.everyPlayer(every = 1.seconds) { player -> }`. */
@SculkExperimental
public fun PaperRuntime.everyPlayer(every: Duration, scope: SculkScope = this.scope, action: suspend (Player) -> Unit): SculkHandle =
    everyPlayer(every.toTicks(), scope, action)

/** One loop per online player, started from a snapshot and from each join, each ending with its player. Thread-safe. */
internal class PlayerLoop(
    private val scope: SculkScope,
    events: SculkEvents,
    private val periodTicks: Int,
    private val action: suspend (Player) -> Unit,
) {
    private class Running(val player: Player, val job: Job)

    private val loops = HashMap<UUID, Running>()
    private val spread = AtomicInteger()

    @Volatile private var closed = false

    private val joins: SculkHandle = events.listen<PlayerJoinEvent>(EventPriority.MONITOR) { start(it.player) }

    /** Stops every player's loop and stops following joins; also closed with [scope]. */
    val handle: SculkHandle = scope.resources.ownedHandle(::close)

    fun startAll(players: Collection<Player>) {
        players.forEach(::start)
    }

    fun start(player: Player) {
        val id = player.uniqueId
        // Offsets cycle through the period, so a server's worth of players is not all run on one tick.
        val offset = 1 + Math.floorMod(spread.getAndIncrement(), periodTicks.coerceAtLeast(1))
        val job = synchronized(loops) {
            if (closed) return
            val running = loops[id]
            if (running != null && running.player === player && running.job.isActive) return
            running?.job?.cancel()
            scope.repeating(player, periodTicks, offset) { action(player) }.also { loops[id] = Running(player, it) }
        }
        // Registered outside the lock and after the entry, so a loop that ended at once is removed again.
        job.invokeOnCompletion { synchronized(loops) { if (loops[id]?.job === job) loops.remove(id) } }
    }

    /** The players with a running loop, for tests and diagnostics. */
    val running: Int get() = synchronized(loops) { loops.size }

    private fun close() {
        val jobs = synchronized(loops) {
            closed = true
            loops.values.map { it.job }.also { loops.clear() }
        }
        joins.close()
        jobs.forEach { it.cancel() }
    }
}
