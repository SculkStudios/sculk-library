package studio.sculk.votifier

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.testkit.FakeClock
import java.net.InetAddress
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AddressRateLimitTest {
    private val clock = FakeClock()
    private val limit = AddressRateLimit(limit = 2, window = 1.minutes, clock = clock)
    private val first = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1))
    private val second = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 2))

    @Test
    fun `an address is refused past its limit and counted on its own`() {
        assertTrue(limit.tryAcquire(first))
        assertTrue(limit.tryAcquire(first))
        assertFalse(limit.tryAcquire(first))
        assertTrue(limit.tryAcquire(second))
    }

    @Test
    fun `addresses of one IPv6 network share a limit and another network has its own`() {
        assertTrue(limit.tryAcquire(InetAddress.getByName("2001:db8::1")))
        assertTrue(limit.tryAcquire(InetAddress.getByName("2001:db8::2")))
        assertFalse(limit.tryAcquire(InetAddress.getByName("2001:db8::3")))
        assertTrue(limit.tryAcquire(InetAddress.getByName("2001:db8:0:1::1")))
    }

    @Test
    fun `an address is let through again once its window has passed`() {
        repeat(3) { limit.tryAcquire(first) }
        clock.advance(61.seconds)

        assertTrue(limit.tryAcquire(first))
    }

    @Test
    fun `idle addresses are forgotten once a window has passed so the table cannot grow under a scan`() {
        (1..200).forEach { limit.tryAcquire(InetAddress.getByAddress(byteArrayOf(10, 1, 0, it.toByte()))) }
        assertEquals(200, limit.tracked)

        clock.advance(2.minutes)
        limit.tryAcquire(first)

        assertEquals(1, limit.tracked)
    }

    @Test
    fun `the table never tracks more addresses than its bound`() {
        (0 until AddressRateLimit.MAX_TRACKED + 10).forEach { index ->
            limit.tryAcquire(InetAddress.getByAddress(byteArrayOf(10, (index shr 16).toByte(), (index shr 8).toByte(), index.toByte())))
        }

        assertTrue(limit.tracked <= AddressRateLimit.MAX_TRACKED)
    }
}
