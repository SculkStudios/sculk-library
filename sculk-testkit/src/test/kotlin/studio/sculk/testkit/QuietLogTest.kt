@file:OptIn(SculkExperimental::class)

package studio.sculk.testkit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.runtime.QuietLog
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.minutes

class QuietLogTest {
    private val clock = FakeClock()
    private val recorded = RecordingLog()
    private var debugging = false
    private val log = QuietLog(recorded, debug = { debugging }, clock = clock)

    private fun messages() = recorded.entries.map { it.message }

    @Test
    fun `a warnOnce key writes its line once until it is reset`() {
        assertTrue(log.warnOnce("vault", "Vault is missing."))
        assertFalse(log.warnOnce("vault", "Vault is missing."))
        assertTrue(log.warnOnce("valkey", "Valkey is missing."))
        assertTrue(log.resetOnce("vault"))
        assertFalse(log.resetOnce("vault"), "a key that is not held is not reset")
        assertTrue(log.warnOnce("vault", "Vault is missing again."))

        assertEquals(listOf("Vault is missing.", "Valkey is missing.", "Vault is missing again."), messages())
        assertTrue(recorded.entries.all { it.level == RecordingLog.Level.WARN })
    }

    @Test
    fun `two quiet logs over one log keep their keys apart`() {
        val other = QuietLog(recorded)
        log.warnOnce("database", "first")
        other.warnOnce("database", "second")
        assertEquals(listOf("first", "second"), messages())
    }

    @Test
    fun `warnEvery writes once per window and counts what it held back`() {
        assertTrue(log.warnEvery("queue", 5.minutes, "The queue is full."))
        clock.advance(1.minutes)
        assertFalse(log.warnEvery("queue", 5.minutes, "The queue is full."))
        assertFalse(log.warnEvery("queue", 5.minutes, "The queue is full."))
        clock.advance(4.minutes)
        assertTrue(log.warnEvery("queue", 5.minutes, "The queue is full."))
        clock.advance(5.minutes)
        assertTrue(log.warnEvery("queue", 5.minutes, "The queue is full."))

        assertEquals(
            listOf(
                "The queue is full.",
                "The queue is full. (2 more like this were held back since the last one.)",
                "The queue is full.",
            ),
            messages(),
        )
    }

    @Test
    fun `debug lines are written only while the debug setting says so, read at each call`() {
        var built = 0
        log.debug("hidden")
        log.debug { "built ${++built}" }
        debugging = true
        log.debug("shown")
        log.debug { "built ${++built}" }

        assertEquals(listOf("[debug] shown", "[debug] built 1"), messages())
        assertEquals(1, built, "a debug lambda is not run while debugging is off")
        assertTrue(log.isDebugging)
    }

    @Test
    fun `plain lines pass through as written`() {
        val cause = IOException("down")
        log.info("hello")
        log.warn("careful", cause)
        log.error("broken")
        assertEquals(
            listOf(
                RecordingLog.Entry(RecordingLog.Level.INFO, "hello", null),
                RecordingLog.Entry(RecordingLog.Level.WARN, "careful", cause),
                RecordingLog.Entry(RecordingLog.Level.ERROR, "broken", null),
            ),
            recorded.entries,
        )
    }

    @Test
    fun `a key used from many threads at once writes its line exactly once`() {
        val pool = Executors.newFixedThreadPool(THREADS)
        val start = CountDownLatch(1)
        val wrote = AtomicInteger()
        repeat(THREADS * 10) {
            pool.execute {
                start.await()
                if (log.warnOnce("race", "once")) wrote.incrementAndGet()
                log.warnEvery("window", 1.minutes, "every")
            }
        }
        start.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
        assertEquals(1, wrote.get())
        assertEquals(listOf("once", "every"), messages().sorted().reversed())
    }

    private companion object {
        const val THREADS = 8
    }
}
