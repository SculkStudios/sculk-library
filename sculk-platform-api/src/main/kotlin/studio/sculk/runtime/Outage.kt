package studio.sculk.runtime

import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.time.SculkClock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Something that can be down, such as a database or a web service, logged on its edges only: the first
 * [failed] while it is up writes one warning, later failures write nothing, and the first [recovered] after
 * that writes one line saying it is back, how long it was down and how many attempts failed. For a retry loop
 * that would otherwise log every attempt:
 *
 * ```kotlin
 * private val database = Outage(sculk.log, "The vote database")
 *
 * when (val read = voters.find(id)) {
 *     is SculkResult.Success -> database.recovered()
 *     is SculkFailure -> database.failed(read)
 * }
 * ```
 *
 * It starts up. Thread-safe: callers racing on one edge write one line between them.
 */
@SculkExperimental
public class Outage(private val log: SculkLog, public val name: String, private val clock: SculkClock = SculkClock.SYSTEM) {
    private val lock = Any()
    private var down = false
    private var since = 0L
    private var failures = 0

    /** Whether the last report was a failure. */
    public val isDown: Boolean get() = synchronized(lock) { down }

    /** How many failures were reported since it went down; 0 while it is up. */
    public val failedAttempts: Int get() = synchronized(lock) { failures }

    /**
     * Reports a failed attempt, [reason] being a sentence that says why, with its [cause] when there is one.
     * Writes a warning when it was up, and nothing while it is already down. Returns whether it wrote.
     */
    public fun failed(reason: String, cause: Throwable? = null): Boolean {
        synchronized(lock) {
            failures++
            if (down) return false
            down = true
            since = clock.monotonicNanos()
        }
        log.warn("$name is unavailable: ${sentence(reason)} Further failures are not logged until it is back.", cause)
        return true
    }

    /** [failed] with [failure]'s description and cause. */
    public fun failed(failure: SculkFailure): Boolean = failed(failure.describe(), failure.cause)

    /** Reports a successful attempt. Writes that it is back when it was down, and nothing otherwise. Returns whether it wrote. */
    public fun recovered(): Boolean {
        val (lasted, attempts) = synchronized(lock) {
            if (!down) return false
            down = false
            ((clock.monotonicNanos() - since).nanoseconds to failures).also { failures = 0 }
        }
        val tries = if (attempts == 1) "1 failed attempt" else "$attempts failed attempts"
        log.info("$name is available again after ${readable(lasted)} down ($tries).")
        return true
    }

    override fun toString(): String = "Outage($name, ${if (isDown) "down" else "up"})"

    private companion object {
        fun sentence(text: String): String {
            val trimmed = text.trim()
            return if (trimmed.isNotEmpty() && trimmed.last() in ".!?") trimmed else "$trimmed."
        }

        fun readable(down: Duration): String = if (down < 1.seconds) "under a second" else down.inWholeSeconds.seconds.toString()
    }
}
