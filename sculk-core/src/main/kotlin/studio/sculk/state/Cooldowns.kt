package studio.sculk.state

import studio.sculk.annotation.SculkExperimental
import studio.sculk.time.SculkClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds

/**
 * Cooldowns by key, in memory: a kit per player, an ability per entity, an announcement per world.
 * [tryUse] starts a key's cooldown only if it is not already running, atomically, so two threads
 * racing for one key never both get through. Expired keys are forgotten as the map is used.
 *
 * Measured on [clock]'s monotonic time, so a test drives it with a fake clock. Lost on restart; a
 * cooldown that must survive one belongs in a database. Thread-safe.
 *
 * ```kotlin
 * private val kits = Cooldowns<UUID>(30.minutes)
 * if (!kits.tryUse(player.uniqueId)) return player.send("<error>Wait <time>.", "time" to kits.remaining(player.uniqueId))
 * ```
 */
@SculkExperimental
public class Cooldowns<K : Any>(public val duration: Duration, private val clock: SculkClock = SculkClock.SYSTEM) {
    init {
        require(duration.isPositive()) { "A cooldown needs a positive duration, but was $duration." }
    }

    private val endsAt = ConcurrentHashMap<K, Long>()
    private val uses = AtomicInteger()

    /** Starts [key]'s cooldown of [duration] and returns true, or returns false while it is still running. */
    public fun tryUse(key: K, duration: Duration = this.duration): Boolean {
        require(duration.isPositive()) { "A cooldown needs a positive duration, but was $duration." }
        if (uses.incrementAndGet() % SWEEP_EVERY == 0) sweep()
        val now = clock.monotonicNanos()
        var started = false
        endsAt.compute(key) { _, end ->
            if (end != null && end - now > 0) {
                end
            } else {
                started = true
                now + duration.inWholeNanoseconds
            }
        }
        return started
    }

    /** Starts or restarts [key]'s cooldown of [duration], whether or not one was running. */
    public fun start(key: K, duration: Duration = this.duration) {
        require(duration.isPositive()) { "A cooldown needs a positive duration, but was $duration." }
        endsAt[key] = clock.monotonicNanos() + duration.inWholeNanoseconds
    }

    /** How long until [key] may be used again; [Duration.ZERO] when it may be now. */
    public fun remaining(key: K): Duration {
        val end = endsAt[key] ?: return Duration.ZERO
        val left = end - clock.monotonicNanos()
        return if (left > 0) left.nanoseconds else Duration.ZERO
    }

    /** True when [key] may be used now. */
    public fun isReady(key: K): Boolean = remaining(key) == Duration.ZERO

    /** Ends [key]'s cooldown now. */
    public fun reset(key: K) {
        endsAt.remove(key)
    }

    /** Ends every cooldown. */
    public fun clear() {
        endsAt.clear()
    }

    /** The keys whose cooldown is still running. */
    public val running: Set<K> get() = clock.monotonicNanos().let { now -> endsAt.filterValues { it - now > 0 }.keys }

    private fun sweep() {
        val now = clock.monotonicNanos()
        endsAt.entries.removeIf { (_, end) -> end - now <= 0 }
    }

    private companion object {
        const val SWEEP_EVERY = 256
    }
}
