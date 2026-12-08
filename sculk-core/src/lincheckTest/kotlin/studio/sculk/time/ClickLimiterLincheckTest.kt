package studio.sculk.time

import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.lincheck.checkInterleavings
import studio.sculk.lincheck.checkModel
import studio.sculk.lincheck.checkStress
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ClickLimiterLincheckTest {
    // Each operation names the instant it clicks at; a backend may report clicks slightly out of order.
    private val at = ThreadLocal.withInitial { 0L }
    private val clock = object : SculkClock {
        override fun now(): Instant = Instant.EPOCH

        override fun monotonicNanos(): Long = at.get()
    }
    private val limiter = ClickLimiter<String>(clock, ClickLimiter.Flood(drops = 2, window = 1.seconds))

    init {
        // Two clicks left, so a scenario reaches the dropped and flooded paths, not only a full bucket.
        repeat(BURST - 2) { limiter.take(PLAYER, KEY, STEP, BURST) }
    }

    /** A click at [millis], and what became of it. */
    @Operation
    fun take(@Param(gen = IntGen::class, conf = "0:60") millis: Int): String {
        at.set(millis * 1_000_000L)
        return limiter.take(PLAYER, KEY, STEP, BURST).name
    }

    @Test
    fun `clicks from many threads behave as some order of them taken one at a time`() = checkModel(this::class)

    @Test
    fun `clicks under real thread contention behave as some order of them taken one at a time`() = checkStress(this::class)

    @Test
    fun `racing clicks at one instant never take more than the bucket holds`() = checkInterleavings {
        val limiter = ClickLimiter<String>(clock)
        repeat(BURST - 1) { limiter.take(PLAYER, KEY, STEP, BURST) }
        val taken = AtomicInteger()
        val clickers = List(3) { thread { if (limiter.admits(PLAYER, KEY, STEP, BURST)) taken.incrementAndGet() } }
        clickers.forEach(Thread::join)
        assertEquals(1, taken.get())
    }

    private companion object {
        val PLAYER = UUID(0, 1)

        // A key with a value hash: Lincheck replaces identity hashes while it analyses, so a key hashed by identity
        // (Unit) before the analysis is filed under another bucket during it and the pre-filled bucket looks empty.
        const val KEY = "slot"
        val STEP = 50.milliseconds
        const val BURST = 20
    }
}
