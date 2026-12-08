package studio.sculk.packet

import kotlin.math.min

/**
 * One viewer's allowance of virtual entity clicks: a bucket of [CAPACITY] refilled at [PER_SECOND],
 * and a count of clicks dropped for want of one. Taken on the connection's thread; synchronized,
 * since a backend may change threads.
 */
internal class ClickBudget(now: Long) {
    private var tokens = CAPACITY.toDouble()
    private var refilled = now
    private var windowStart = now
    private var dropped = 0
    private var flooded = false

    enum class Outcome { TAKEN, DROPPED, FLOODED }

    @Synchronized
    fun take(now: Long): Outcome {
        tokens = min(CAPACITY.toDouble(), tokens + (now - refilled).coerceAtLeast(0) * PER_SECOND / NANOS_PER_SECOND)
        refilled = now
        if (tokens >= 1.0) {
            tokens -= 1.0
            return Outcome.TAKEN
        }
        if (now - windowStart > WINDOW_NANOS) {
            windowStart = now
            dropped = 0
        }
        dropped++
        if (dropped > KICK_AFTER && !flooded) {
            flooded = true
            return Outcome.FLOODED
        }
        return Outcome.DROPPED
    }

    companion object {
        const val CAPACITY = 20
        const val PER_SECOND = 20.0

        /** Clicks dropped within [WINDOW_NANOS] before the viewer is kicked: far beyond what a hand on a mouse sends. */
        const val KICK_AFTER = 100
        const val WINDOW_NANOS = 5_000_000_000L
        private const val NANOS_PER_SECOND = 1_000_000_000.0
    }
}
