package studio.sculk.runtime

import studio.sculk.annotation.SculkExperimental
import studio.sculk.time.SculkClock
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/**
 * A [SculkLog] that keeps repeated lines out of the log, for a component that would otherwise log the same
 * problem on every attempt:
 *
 * ```kotlin
 * private val log = QuietLog(sculk.log, debug = { config.debug })
 *
 * log.warnOnce("vault", "Vault is not installed; paid rewards are kept in /vote claim.")
 * log.warnEvery("queue-full", 5.minutes, "The reward queue is full; new rewards wait.")
 * log.debug { "Vote from $service counted for $player." }
 * ```
 *
 * [warnOnce] writes a key's line once until [resetOnce]; [warnEvery] writes it at most once per window, saying
 * how many it held back; [debug] writes only while the `debug` function answers true, asked at each call so a reload
 * turns it on or off. [info], [warn] and [error] pass to [log] as written. Keys belong to this instance, so two
 * components each keep their own `"database"`. Keep keys to a fixed set: one key per player or per value grows
 * without bound.
 *
 * Thread-safe. A line held back costs one map lookup and no allocation beyond the message the caller built;
 * pass [debug] a lambda to build nothing while debugging is off.
 */
@SculkExperimental
public class QuietLog(private val log: SculkLog, debug: () -> Boolean = { false }, private val clock: SculkClock = SculkClock.SYSTEM) :
    SculkLog {
    private val debugging = debug
    private val once: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val windows = ConcurrentHashMap<String, Window>()

    /** Whether [debug] lines are written now. */
    public val isDebugging: Boolean get() = debugging()

    override fun info(message: String): Unit = log.info(message)

    override fun warn(message: String, cause: Throwable?): Unit = log.warn(message, cause)

    override fun error(message: String, cause: Throwable?): Unit = log.error(message, cause)

    /**
     * Writes [message] as a warning the first time [key] is used, and nothing after that until [resetOnce]
     * forgets the key. Returns whether it wrote.
     */
    public fun warnOnce(key: String, message: String, cause: Throwable? = null): Boolean {
        if (!once.add(key)) return false
        log.warn(message, cause)
        return true
    }

    /** Lets [warnOnce] write [key]'s line again, as when what it warned about was fixed. Returns whether the key was held. */
    public fun resetOnce(key: String): Boolean {
        windows.remove(key)
        return once.remove(key)
    }

    /**
     * Writes [message] as a warning at most once per [window] for [key]. The first line after a quiet spell says
     * how many were held back since the last one written. Returns whether it wrote.
     */
    public fun warnEvery(key: String, window: Duration, message: String, cause: Throwable? = null): Boolean {
        require(window.isPositive()) { "A warnEvery window is positive, but was $window." }
        val now = clock.monotonicNanos()
        val held = windows.computeIfAbsent(key) { Window() }.pass(now, window.inWholeNanoseconds) ?: return false
        log.warn(if (held == 0) message else "$message ($held more like this were held back since the last one.)", cause)
        return true
    }

    /** Writes [message] as an information line marked `[debug]` while debugging is on. */
    public fun debug(message: String) {
        if (debugging()) log.info("[debug] $message")
    }

    /** Builds and writes [message] as [debug] does, only while debugging is on. */
    public fun debug(message: () -> String) {
        if (debugging()) log.info("[debug] ${message()}")
    }

    /** One [warnEvery] key: when it last wrote, and how many lines it held back since. */
    private class Window {
        private var last = Long.MIN_VALUE
        private var held = 0

        /** The held-back count to report when a line may be written at [now], or null when it is held back too. */
        @Synchronized
        fun pass(now: Long, window: Long): Int? {
            if (last != Long.MIN_VALUE && now - last < window) {
                held++
                return null
            }
            last = now
            return held.also { held = 0 }
        }
    }

    override fun toString(): String = "QuietLog($log)"
}
