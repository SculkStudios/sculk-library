package studio.sculk.time

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.time.ClickLimiter.Outcome
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ClickLimiterTest {
    private var nanos = 0L
    private val clock = object : SculkClock {
        override fun now(): Instant = Instant.EPOCH

        override fun monotonicNanos(): Long = nanos
    }
    private val steve = UUID(0, 1)
    private val alex = UUID(0, 2)

    private fun advance(millis: Long) {
        nanos += millis * 1_000_000
    }

    @Test
    fun `a cooldown lets one click through per interval however fast the player clicks`() {
        val limiter = ClickLimiter<String>(clock)
        val admitted = (1..10).count {
            advance(10)
            limiter.admits(steve, "button", 200.milliseconds)
        }
        assertEquals(1, admitted)
        advance(200)
        assertTrue(limiter.admits(steve, "button", 200.milliseconds))
    }

    @Test
    fun `each key and each player has a cooldown of its own`() {
        val limiter = ClickLimiter<String>(clock)
        assertTrue(limiter.admits(steve, "left", 1.seconds))
        assertTrue(limiter.admits(steve, "right", 1.seconds))
        assertTrue(limiter.admits(alex, "left", 1.seconds))
        assertFalse(limiter.admits(steve, "left", 1.seconds))
    }

    @Test
    fun `a burst is taken at once and then refills one click per interval`() {
        val limiter = ClickLimiter<Unit>(clock)
        repeat(20) { assertTrue(limiter.admits(steve, Unit, 50.milliseconds, burst = 20)) }
        assertFalse(limiter.admits(steve, Unit, 50.milliseconds, burst = 20))
        advance(50)
        assertTrue(limiter.admits(steve, Unit, 50.milliseconds, burst = 20))
        assertFalse(limiter.admits(steve, Unit, 50.milliseconds, burst = 20))
    }

    @Test
    fun `a zero interval admits every click and remembers nothing`() {
        val limiter = ClickLimiter<Unit>(clock)
        repeat(3) { assertTrue(limiter.admits(steve, Unit, Duration.ZERO)) }
        assertEquals(0, limiter.size)
    }

    @Test
    fun `a player who keeps clicking past the limit is reported as a flood exactly once`() {
        val limiter = ClickLimiter<Unit>(clock, ClickLimiter.Flood(drops = 3, window = 5.seconds))
        assertEquals(Outcome.ADMITTED, limiter.take(steve, Unit, 1.seconds))
        val outcomes = List(6) { limiter.take(steve, Unit, 1.seconds) }
        assertEquals(List(3) { Outcome.DROPPED } + Outcome.FLOODED + List(2) { Outcome.DROPPED }, outcomes)
    }

    @Test
    fun `drops spread over more than the window are no flood`() {
        val limiter = ClickLimiter<Unit>(clock, ClickLimiter.Flood(drops = 3, window = 1.seconds))
        limiter.take(steve, Unit, 10.seconds)
        repeat(10) {
            assertEquals(Outcome.DROPPED, limiter.take(steve, Unit, 10.seconds))
            advance(600)
        }
    }

    @Test
    fun `forgetting a player starts their clicks afresh`() {
        val limiter = ClickLimiter<Unit>(clock)
        limiter.admits(steve, Unit, 1.seconds)
        limiter.forget(steve)
        assertEquals(0, limiter.size)
        assertTrue(limiter.admits(steve, Unit, 1.seconds))
    }

    @Test
    fun `keys that came and went are pruned once their cooldown passed`() {
        val limiter = ClickLimiter<Int>(clock)
        repeat(40) { assertTrue(limiter.admits(steve, it, 100.milliseconds)) }
        advance(100)
        assertTrue(limiter.admits(steve, 1_000, 100.milliseconds))
        // Pruned keys are full again, so a click on one is admitted as it would have been.
        assertTrue(limiter.admits(steve, 0, 100.milliseconds))
        assertFalse(limiter.admits(steve, 1_000, 100.milliseconds))
    }
}
