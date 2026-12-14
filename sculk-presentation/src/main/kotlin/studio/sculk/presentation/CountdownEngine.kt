@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation

import net.kyori.adventure.sound.Sound
import org.bukkit.entity.Player
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.EntityRef
import studio.sculk.execution.EntityResult
import studio.sculk.execution.SculkScope
import studio.sculk.execution.delayTicks
import studio.sculk.execution.toTicks
import studio.sculk.execution.withEntity
import studio.sculk.execution.withGlobal
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration

/** One player as a warmup or a countdown sees them. [PaperCountdowns] draws on a server; `FakeCountdowns` records. */
internal interface TimerViewer {
    val player: Player
    val ref: EntityRef

    /** Where the player stands, equal for two reads in the same block; read on the player's thread. */
    fun spot(): Any?

    /** Shows [seconds] left, [progress] of the whole still to go, from any thread. */
    fun draw(display: TimerDisplay, seconds: Int, progress: Float)

    fun sound(sound: Sound)

    /**
     * Takes down what [draw] showed, from any thread. With [keepText], an action bar or title is left to
     * fade: a warmup replacing this one draws the same line, which clearing could blank.
     */
    fun clear(display: TimerDisplay, keepText: Boolean = false)
}

/**
 * The timing shared by every [Countdowns]: one tick at a time on the owning thread, redrawing only when
 * the whole second shown changes. Thread-safe.
 */
internal class CountdownEngine {
    private class Warmup(val cancelOn: Set<WarmupCancel>) {
        val cause = AtomicReference<WarmupCancel?>()

        fun interrupt(reason: WarmupCancel) {
            if (reason in cancelOn || reason in ALWAYS) cause.compareAndSet(null, reason)
        }
    }

    private val warmups = ConcurrentHashMap<UUID, Warmup>()

    /** Whether any warmup is running; lets event handlers skip their lookup on a busy server. */
    val anyWarmingUp: Boolean get() = warmups.isNotEmpty()

    fun isWarmingUp(player: UUID): Boolean = warmups.containsKey(player)

    /** Ends [player]'s warmup at its next tick, if it cancels on [reason]. From any thread. */
    fun interrupt(player: UUID, reason: WarmupCancel) {
        warmups[player]?.interrupt(reason)
    }

    suspend fun warmup(
        viewer: TimerViewer,
        duration: Duration,
        cancelOn: Set<WarmupCancel>,
        show: TimerDisplay,
        scope: SculkScope?,
    ): WarmupResult {
        if (!duration.isPositive()) return WarmupResult.Completed
        val total = duration.toTicks()
        val warmup = Warmup(cancelOn)
        val id = viewer.player.uniqueId
        warmups.put(id, warmup)?.interrupt(WarmupCancel.REPLACED)
        val closing = onClosing(scope) { warmup.interrupt(WarmupCancel.SCOPE_CLOSED) }
        try {
            return when (val outcome = withEntity(viewer.ref) { tick(viewer, warmup, total, show) }) {
                is EntityResult.Ran -> outcome.value
                is EntityResult.Gone -> WarmupResult.Cancelled(WarmupCancel.QUIT)
            }
        } finally {
            warmups.remove(id, warmup)
            closing?.close()
        }
    }

    private suspend fun tick(viewer: TimerViewer, warmup: Warmup, total: Int, show: TimerDisplay): WarmupResult {
        val start = viewer.spot()
        var left = total
        var shown = 0
        try {
            while (true) {
                warmup.cause.get()?.let { return WarmupResult.Cancelled(it) }
                if (WarmupCancel.MOVE in warmup.cancelOn && viewer.spot() != start) return WarmupResult.Cancelled(WarmupCancel.MOVE)
                if (left == 0) return WarmupResult.Completed
                val seconds = secondsIn(left)
                if (seconds != shown) {
                    shown = seconds
                    viewer.draw(show, seconds, left.toFloat() / total)
                }
                delayTicks(1)
                left--
            }
        } finally {
            if (shown != 0) viewer.clear(show, keepText = warmup.cause.get() == WarmupCancel.REPLACED)
        }
    }

    suspend fun countdown(
        duration: Duration,
        show: TimerDisplay,
        sound: Sound?,
        cancelWhen: () -> Boolean,
        scope: SculkScope?,
        audience: () -> Collection<Player>,
        viewerOf: (Player) -> TimerViewer,
    ): CountdownResult {
        if (!duration.isPositive()) return CountdownResult.Completed
        val total = duration.toTicks()
        val closed = AtomicBoolean()
        val closing = onClosing(scope) { closed.set(true) }
        val run = CountdownRun(total, show, sound, audience, viewerOf)
        try {
            return withGlobal { run.ticks(closed::get, cancelWhen) }
        } finally {
            closing?.close()
        }
    }

    /** One countdown, run on the global thread; its viewers are kept so a player's boss bar stays the same one. */
    private class CountdownRun(
        private val total: Int,
        private val show: TimerDisplay,
        private val sound: Sound?,
        private val audience: () -> Collection<Player>,
        private val viewerOf: (Player) -> TimerViewer,
    ) {
        private val drawn = HashMap<UUID, TimerViewer>()

        suspend fun ticks(closed: () -> Boolean, cancelWhen: () -> Boolean): CountdownResult {
            var left = total
            var shown = 0
            try {
                while (true) {
                    if (closed()) return CountdownResult.Cancelled(CountdownCancel.SCOPE_CLOSED)
                    if (cancelWhen()) return CountdownResult.Cancelled(CountdownCancel.CONDITION)
                    if (left == 0) return CountdownResult.Completed
                    val seconds = secondsIn(left)
                    if (seconds != shown) {
                        shown = seconds
                        draw(seconds, left.toFloat() / total)
                    }
                    delayTicks(1)
                    left--
                }
            } finally {
                drawn.values.forEach { it.clear(show) }
            }
        }

        /** Draws [seconds] for everyone in the audience now, and clears anyone who left it. */
        private fun draw(seconds: Int, progress: Float) {
            val players = audience()
            val present = HashSet<UUID>(players.size)
            for (player in players) {
                val id = player.uniqueId
                present += id
                // A player who rejoined is a new Player: what was drawn for the old session goes with it.
                val viewer = drawn[id]?.takeIf { it.player === player } ?: viewerOf(player).also { drawn.put(id, it)?.clear(show) }
                viewer.draw(show, seconds, progress)
                sound?.let(viewer::sound)
            }
            drawn.keys.filter { it !in present }.forEach { id -> drawn.remove(id)?.clear(show) }
        }
    }

    private fun onClosing(scope: SculkScope?, action: () -> Unit): SculkHandle? {
        if (scope == null) return null
        return try {
            scope.resources.onClosing(action)
        } catch (_: IllegalStateException) {
            // Already closed: onClosing ran the action at once.
            null
        }
    }

    private companion object {
        val ALWAYS = setOf(WarmupCancel.QUIT, WarmupCancel.REPLACED, WarmupCancel.SCOPE_CLOSED)
    }
}

private fun secondsIn(ticks: Int): Int = Math.ceilDiv(ticks, TICKS_PER_SECOND)

private const val TICKS_PER_SECOND = 20
