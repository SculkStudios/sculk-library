package studio.sculk.testkit

import studio.sculk.annotation.SculkExperimental
import studio.sculk.command.CooldownStore
import studio.sculk.time.SculkClock
import kotlin.time.Duration

/**
 * A [CooldownStore] for tests, standing in for a persistent or shared one: a window runs until the
 * test ends it with [expire], however much time passes, and reports its full length as the time left.
 * Hand one store to several cooldowns to model servers that share it. The clock is ignored. Thread-safe.
 */
@SculkExperimental
public class FakeCooldownStore : CooldownStore {
    private val windows = HashMap<String, Duration>()

    /** The keys whose window is running. */
    public val running: Set<String> get() = synchronized(windows) { windows.keys.toSet() }

    override suspend fun start(key: String, duration: Duration, clock: SculkClock): Duration? = synchronized(windows) {
        windows[key] ?: run {
            windows[key] = duration
            null
        }
    }

    /** Ends [key]'s window, as its time running out would. */
    public fun expire(key: String) {
        synchronized(windows) { windows.remove(key) }
    }
}
