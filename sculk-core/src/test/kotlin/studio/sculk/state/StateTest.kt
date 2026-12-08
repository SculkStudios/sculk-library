@file:OptIn(SculkExperimental::class)

package studio.sculk.state

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.time.SculkClock
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class StateTest {
    private class TestClock : SculkClock {
        @Volatile
        var nanos = 0L

        override fun now(): Instant = Instant.EPOCH.plusNanos(nanos)

        override fun monotonicNanos(): Long = nanos

        fun advance(duration: Duration) {
            nanos += duration.inWholeNanoseconds
        }
    }

    private val clock = TestClock()

    @Test
    fun `a cooldown refuses a second use until it has run out`() {
        val kits = Cooldowns<String>(30.seconds, clock)
        assertTrue(kits.tryUse("Steve"))
        assertFalse(kits.tryUse("Steve"))
        clock.advance(10.seconds)
        assertEquals(20.seconds, kits.remaining("Steve"))
        clock.advance(20.seconds)
        assertTrue(kits.isReady("Steve"))
        assertTrue(kits.tryUse("Steve"))
    }

    @Test
    fun `keys cool down independently and reset ends one at once`() {
        val kits = Cooldowns<String>(30.seconds, clock)
        kits.tryUse("Steve")
        assertTrue(kits.tryUse("Alex"))
        kits.reset("Steve")
        assertTrue(kits.tryUse("Steve"))
        assertEquals(setOf("Steve", "Alex"), kits.running)
    }

    @Test
    fun `racing threads get one use of a key between them`() {
        val kits = Cooldowns<String>(30.seconds, clock)
        val pool = Executors.newFixedThreadPool(8)
        val start = CountDownLatch(1)
        val won = AtomicInteger()
        repeat(64) {
            pool.execute {
                start.await()
                if (kits.tryUse("Steve")) won.incrementAndGet()
            }
        }
        start.countDown()
        pool.shutdown()
        pool.awaitTermination(10, TimeUnit.SECONDS)
        assertEquals(1, won.get())
    }

    @Test
    fun `a cooldown needs a positive duration`() {
        assertThrows<IllegalArgumentException> { Cooldowns<String>(Duration.ZERO, clock) }
    }

    @Test
    fun `metadata is typed per key and separate per owner`() {
        val combo = MetaKey<Int>("combo")
        val title = MetaKey<String>("title")
        val meta = Metadata<String>(clock)
        meta.set("Steve", combo, 3)
        meta.set("Steve", title, "Champion")
        assertEquals(3, meta.find("Steve", combo))
        assertEquals("Champion", meta.find("Steve", title))
        assertNull(meta.find("Alex", combo))
    }

    @Test
    fun `two keys with the same name never share a value`() {
        val meta = Metadata<String>(clock)
        meta.set("Steve", MetaKey<Int>("combo"), 3)
        assertNull(meta.find("Steve", MetaKey<Int>("combo")))
    }

    @Test
    fun `a value with a ttl reads as absent once it expires and a sweep forgets the owner`() {
        val combo = MetaKey<Int>("combo", ttl = 3.seconds)
        val meta = Metadata<String>(clock)
        meta.set("Steve", combo, 1)
        clock.advance(3.seconds)
        assertNull(meta.find("Steve", combo))
        meta.set("Alex", combo, 1)
        clock.advance(4.seconds)
        meta.sweep()
        assertEquals(0, meta.ownerCount)
    }

    @Test
    fun `update counts atomically and renews the ttl`() {
        val combo = MetaKey<Int>("combo", ttl = 3.seconds)
        val meta = Metadata<String>(clock)
        assertEquals(1, meta.update("Steve", combo) { (it ?: 0) + 1 })
        clock.advance(2.seconds)
        assertEquals(2, meta.update("Steve", combo) { (it ?: 0) + 1 })
        clock.advance(2.seconds)
        assertEquals(2, meta.find("Steve", combo), "the second update renewed the ttl")
        clock.advance(2.seconds)
        assertEquals(1, meta.update("Steve", combo) { (it ?: 0) + 1 }, "an expired value counts as absent")
    }

    @Test
    fun `clearing an owner forgets every value it had`() {
        val combo = MetaKey<Int>("combo")
        val meta = Metadata<String>(clock)
        meta.set("Steve", combo, 3)
        meta.clear("Steve")
        assertNull(meta.find("Steve", combo))
        assertEquals(0, meta.ownerCount)
    }
}
