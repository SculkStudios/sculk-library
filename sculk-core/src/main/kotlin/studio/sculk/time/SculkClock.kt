package studio.sculk.time

import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Time as Sculk reads it. Everything that waits, expires or timestamps takes a clock rather than
 * reading the system, so tests can control it.
 */
@SculkStable
public interface SculkClock {
    /** Wall-clock time, for timestamps and calendars. */
    public fun now(): Instant

    /** A monotonic reading in nanoseconds, for measuring elapsed time. Only differences are meaningful. */
    public fun monotonicNanos(): Long

    @SculkStable
    public companion object {
        public val SYSTEM: SculkClock = object : SculkClock {
            override fun now(): Instant = Instant.now()

            override fun monotonicNanos(): Long = System.nanoTime()

            override fun toString(): String = "SculkClock.SYSTEM"
        }
    }
}

/**
 * This clock as a [java.time.Clock] in [zone], for libraries and `java.time` calls that take one,
 * such as `LocalDate.now(clock)`. It reads [SculkClock.now] on every call, so a test clock moved
 * after the view was made moves the view too. Two views are equal when they read one clock in one zone.
 */
@SculkExperimental
public fun SculkClock.asJavaClock(zone: ZoneId = ZoneOffset.UTC): Clock = JavaClockView(this, zone)

private class JavaClockView(private val clock: SculkClock, private val zone: ZoneId) : Clock() {
    override fun getZone(): ZoneId = zone

    override fun withZone(zone: ZoneId): Clock = if (zone == this.zone) this else JavaClockView(clock, zone)

    override fun instant(): Instant = clock.now()

    override fun equals(other: Any?): Boolean = other is JavaClockView && other.clock == clock && other.zone == zone

    override fun hashCode(): Int = clock.hashCode() * 31 + zone.hashCode()

    override fun toString(): String = "JavaClock($clock, $zone)"
}
