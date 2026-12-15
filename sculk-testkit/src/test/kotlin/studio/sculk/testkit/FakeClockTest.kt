package studio.sculk.testkit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.time.asJavaClock
import java.time.Instant
import java.time.LocalDate
import kotlin.time.Duration.Companion.hours

@OptIn(SculkExperimental::class)
class FakeClockTest {
    @Test
    fun `a fake clock seen as a java clock moves when the test advances it`() {
        val clock = FakeClock(Instant.parse("2026-12-31T22:00:00Z"))
        val java = clock.asJavaClock()
        assertEquals(LocalDate.parse("2026-12-31"), LocalDate.now(java))
        clock.advance(3.hours)
        assertEquals(LocalDate.parse("2027-01-01"), LocalDate.now(java))
        assertEquals(clock.now(), java.instant())
    }
}
