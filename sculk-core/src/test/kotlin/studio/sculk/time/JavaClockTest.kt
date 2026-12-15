package studio.sculk.time

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

@OptIn(SculkExperimental::class)
class JavaClockTest {
    private class Settable(var at: Instant) : SculkClock {
        override fun now(): Instant = at

        override fun monotonicNanos(): Long = 0
    }

    @Test
    fun `a java clock reads the sculk clock on every call, so moving it moves the view`() {
        val clock = Settable(Instant.parse("2026-12-31T23:30:00Z"))
        val java = clock.asJavaClock()
        assertEquals(LocalDate.parse("2026-12-31"), LocalDate.now(java))
        clock.at = Instant.parse("2027-01-01T00:30:00Z")
        assertEquals(LocalDate.parse("2027-01-01"), LocalDate.now(java))
        assertEquals(clock.at.toEpochMilli(), java.millis())
    }

    @Test
    fun `the zone decides the calendar day while the instant stays the clock's`() {
        val clock = Settable(Instant.parse("2026-12-31T23:30:00Z"))
        val amsterdam = clock.asJavaClock(ZoneId.of("Europe/Amsterdam"))
        assertEquals(LocalDate.parse("2027-01-01"), LocalDate.now(amsterdam))
        assertEquals(ZoneOffset.UTC, amsterdam.withZone(ZoneOffset.UTC).zone)
        assertEquals(clock.at, amsterdam.withZone(ZoneOffset.UTC).instant())
    }

    @Test
    fun `two views of one clock in one zone are equal, and a different zone is not`() {
        val clock = Settable(Instant.EPOCH)
        assertEquals(clock.asJavaClock(), clock.asJavaClock())
        assertEquals(clock.asJavaClock().hashCode(), clock.asJavaClock().hashCode())
        assertNotEquals(clock.asJavaClock(), clock.asJavaClock(ZoneId.of("Europe/Amsterdam")))
    }
}
