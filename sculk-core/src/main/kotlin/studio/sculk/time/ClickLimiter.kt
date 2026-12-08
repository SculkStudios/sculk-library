package studio.sculk.time

import studio.sculk.annotation.SculkInternal
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/**
 * How often a player's clicks may run something, the one limiter every module that takes clicks shares.
 * Per player and [K], at most `burst` clicks at once, then one per `interval`. With [flood], a player
 * whose clicks keep being dropped is reported [Outcome.FLOODED] once, so the caller can kick them.
 *
 * Thread-safe: each player clicks from their own thread, and a packet backend may change threads.
 * Not API.
 */
@SculkInternal
public class ClickLimiter<K : Any>(private val clock: SculkClock, private val flood: Flood? = null) {
    /** More than [drops] dropped clicks within [window] is a flood. */
    @SculkInternal
    public class Flood(public val drops: Int, public val window: Duration)

    /** What became of one click. */
    @SculkInternal
    public enum class Outcome { ADMITTED, DROPPED, FLOODED }

    private val players = ConcurrentHashMap<UUID, ConcurrentHashMap<K, Bucket>>()

    /**
     * Takes one click by [player] on [key] from a bucket of [burst] refilled one per [interval]. A zero
     * interval admits every click and keeps nothing.
     */
    public fun take(player: UUID, key: K, interval: Duration, burst: Int = 1): Outcome {
        require(burst >= 1) { "a burst is at least one click, not $burst" }
        val step = interval.inWholeNanoseconds
        if (step <= 0) return Outcome.ADMITTED
        val now = clock.monotonicNanos()
        val keys = players.computeIfAbsent(player) { ConcurrentHashMap() }
        val outcome = keys.computeIfAbsent(key) { Bucket(now) }.take(now, step, burst, flood)
        // Keys such as respawned interactions come and go, so a long session would otherwise keep every one.
        if (outcome == Outcome.ADMITTED && keys.size > PRUNE_ABOVE) keys.values.removeIf { it.isFull(now) }
        return outcome
    }

    /** Whether [take] admits the click. */
    public fun admits(player: UUID, key: K, interval: Duration, burst: Int = 1): Boolean =
        take(player, key, interval, burst) == Outcome.ADMITTED

    /** Forgets everything about [player], when they leave. */
    public fun forget(player: UUID) {
        players.remove(player)
    }

    /** How many players the limiter holds anything for. */
    public val size: Int get() = players.size

    /**
     * A token bucket kept as the instant it is full again (GCRA): a click is admitted while that instant
     * is at most `burst - 1` steps away, and moves it one step on.
     */
    private class Bucket(created: Long) {
        private var fullAt = created
        private var windowStart = created
        private var dropped = 0
        private var flooded = false

        @Synchronized
        fun take(now: Long, step: Long, burst: Int, flood: Flood?): Outcome {
            if (now - (fullAt - (burst - 1) * step) >= 0) {
                fullAt = maxOf(fullAt, now) + step
                return Outcome.ADMITTED
            }
            flood ?: return Outcome.DROPPED
            if (now - windowStart > flood.window.inWholeNanoseconds) {
                windowStart = now
                dropped = 0
            }
            dropped++
            if (dropped > flood.drops && !flooded) {
                flooded = true
                return Outcome.FLOODED
            }
            return Outcome.DROPPED
        }

        @Synchronized
        fun isFull(now: Long): Boolean = now - fullAt >= 0 && dropped == 0
    }

    private companion object {
        const val PRUNE_ABOVE = 32
    }
}
