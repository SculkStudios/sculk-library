package studio.sculk.world

import org.bukkit.WeatherType
import org.bukkit.entity.Player
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.EntityResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.currentExecution
import studio.sculk.paper.ref
import studio.sculk.paper.withEntity
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What one player sees differently from their world: their own weather and how far they see and
 * simulate. Each change runs on the player's thread and returns a handle owned by a scope; closing
 * it, from any thread, undoes the change on their thread. Paper keeps these only while the player
 * stays online.
 */
@SculkExperimental
public object PlayerViews {
    /** The farthest view or simulation distance Minecraft allows, in chunks. */
    public const val MAX_DISTANCE: Int = 32

    /** The nearest view or simulation distance Minecraft allows, in chunks. */
    public const val MIN_DISTANCE: Int = 2

    private const val NO_OVERRIDE = -1

    /**
     * Shows [player] clear skies or rain whatever their world's weather, a sunny lobby in a stormy
     * world. Minecraft has no thunder for one player. Fails with [SculkFailure.InvalidInput] when
     * the player left first; throws [IllegalStateException] for a closed [scope]. Closing gives the
     * player their world's weather again unless something else has set theirs since.
     * Call from a coroutine on any thread: the change runs on [player]'s own thread, and the caller resumes
     * in its own context.
     */
    public suspend fun weather(player: Player, weather: WeatherType, scope: ResourceScope): SculkResult<PlayerView> {
        check(!scope.isClosed) { "Cannot change a player's weather for closed scope '${scope.name}'." }
        val executor = currentExecution().executor
        val shown = withEntity(player) {
            player.setPlayerWeather(weather)
            Override(player, executor, still = { player.playerWeather == weather }, restore = { player.resetPlayerWeather() })
        }
        return own(shown, scope, player)
    }

    /**
     * Sets how many chunks around [player] they are sent ([view]) and the server ticks for them
     * ([simulation]), each from [MIN_DISTANCE] to [MAX_DISTANCE] and unchanged when null; a far view
     * for a builder, a near one for a crowded event. The server's own limits still apply, and
     * `Player#getViewDistance` reports the change from the next tick. Closing the handle returns the
     * player to their world's distances, so with two handles open the first to close ends both.
     * [SculkFailure.InvalidInput] for a distance out of range or a player who left; throws
     * [IllegalStateException] for a closed [scope].
     */
    public suspend fun distances(player: Player, view: Int?, simulation: Int?, scope: ResourceScope): SculkResult<PlayerView> {
        check(!scope.isClosed) { "Cannot change a player's distances for closed scope '${scope.name}'." }
        listOfNotNull(view, simulation).firstOrNull { it !in MIN_DISTANCE..MAX_DISTANCE }?.let {
            return SculkFailure.InvalidInput("view or simulation distance", "$MIN_DISTANCE to $MAX_DISTANCE chunks", "$it")
        }
        val executor = currentExecution().executor
        val shown = withEntity(player) {
            view?.let(player::setViewDistance)
            simulation?.let(player::setSimulationDistance)
            // Paper holds a player's distances as overrides of the world's, and -1 clears one; the getters
            // report the effective distance a tick later, so they cannot tell whether the override is still ours.
            Override(player, executor, still = { true }) {
                if (view != null) player.viewDistance = NO_OVERRIDE
                if (simulation != null) player.simulationDistance = NO_OVERRIDE
            }
        }
        return own(shown, scope, player)
    }

    private fun own(shown: EntityResult<Override>, scope: ResourceScope, player: Player): SculkResult<PlayerView> {
        val handle = (shown as? EntityResult.Ran)?.value
            ?: return SculkFailure.InvalidInput("player ${player.name}", "a player who is online", "a player who left")
        return SculkResult.success(scope.own(handle))
    }
}

/** A change [PlayerViews] made for one player. Idempotent to close. */
@SculkExperimental
public interface PlayerView : SculkHandle {
    /** The player who sees it. */
    public val player: UUID

    /** Whether the player still sees this change: not closed, online, and, for weather, not set again since. Any thread. */
    public val isShown: Boolean
}

private class Override(
    private val bukkit: Player,
    private val executor: SculkExecutor,
    private val still: () -> Boolean,
    private val restore: () -> Unit,
) : PlayerView {
    private val closed = AtomicBoolean()

    override val player: UUID = bukkit.uniqueId

    // Reads Paper's state off the player's thread; a torn read only makes the answer stale.
    override val isShown: Boolean get() = !closed.get() && bukkit.isOnline && still()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val context = ExecutionContext.Entity(bukkit.ref)
        if (executor.owns(context)) {
            putBack()
            return
        }
        try {
            executor.schedule(
                context,
                0,
                object : SculkExecutor.Work {
                    override fun run() = putBack()
                },
            )
        } catch (refused: IllegalStateException) {
            // The runtime is shutting down and schedules nothing; the player keeps the change until they leave.
        }
    }

    private fun putBack() {
        if (bukkit.isOnline && still()) restore()
    }

    override fun toString(): String = "PlayerView($player, shown=$isShown)"
}
