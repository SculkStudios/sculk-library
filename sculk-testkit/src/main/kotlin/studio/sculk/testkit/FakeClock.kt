package studio.sculk.testkit

import studio.sculk.annotation.SculkStable
import studio.sculk.execution.SculkExecutor
import studio.sculk.time.SculkClock
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.toJavaDuration

/**
 * A [SculkClock] that moves only when the test moves it. Wall-clock and monotonic time advance
 * together. Thread-safe. [asJavaClock][studio.sculk.time.asJavaClock] gives it to code that takes a
 * `java.time.Clock`.
 */
@SculkStable
public class FakeClock(start: Instant = Instant.parse("2026-01-01T00:00:00Z")) : SculkClock {
    private val lock = Any()
    private var wall = start
    private var nanos = 0L

    override fun now(): Instant = synchronized(lock) { wall }

    override fun monotonicNanos(): Long = synchronized(lock) { nanos }

    /** Moves both clocks forward by [duration], which must be finite and not negative. */
    public fun advance(duration: Duration) {
        require(!duration.isNegative() && duration.isFinite()) { "A clock moves forward by finite time, not $duration." }
        synchronized(lock) {
            wall += duration.toJavaDuration()
            nanos += duration.inWholeNanoseconds
        }
    }

    /** Advances by [ticks] server ticks of [SculkExecutor.MILLIS_PER_TICK] each. */
    public fun advanceTicks(ticks: Int): Unit = advance((ticks * SculkExecutor.MILLIS_PER_TICK).milliseconds)
}
