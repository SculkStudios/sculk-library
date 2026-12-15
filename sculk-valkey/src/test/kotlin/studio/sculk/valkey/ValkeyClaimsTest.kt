package studio.sculk.valkey

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.getOrThrow
import studio.sculk.time.SculkClock
import studio.sculk.valkey.testing.FakeValkey
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ValkeyClaimsTest {
    private fun TestScope.clock(): SculkClock = object : SculkClock {
        override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)

        override fun monotonicNanos(): Long = testScheduler.currentTime * 1_000_000
    }

    /** Keys whose claims reach Valkey but whose answers are lost [lost] times, as a timed-out `SET NX` that ran. */
    private class LostAnswers(private val keys: ValkeyKeys, lost: Int) : ValkeyKeys by keys {
        val left = AtomicInteger(lost)

        override suspend fun setIfAbsent(key: String, value: String, ttl: Duration?): SculkResult<Boolean> {
            val answer = keys.setIfAbsent(key, value, ttl)
            if (left.getAndDecrement() <= 0) return answer
            return SculkFailure.Timeout("'claim $key' on Valkey", 10.seconds)
        }
    }

    @Test
    fun `of many servers racing for one key exactly one wins and the others see who holds it`() = runTest {
        val valkey = FakeValkey()
        val outcomes = withContext(Dispatchers.Default) {
            (1..40).map { server ->
                async { ValkeyClaims(valkey.keys("net"), "server-$server").claim("vote:steve:1", 1.minutes) }
            }.awaitAll()
        }
        val winners = outcomes.filterIsInstance<ClaimOutcome.Won>()
        assertEquals(1, winners.size)
        val holder = ValkeyClaims.holderOf(valkey.entries().getValue("net:vote:steve:1"))
        outcomes.filterIsInstance<ClaimOutcome.HeldBy>().forEach { assertEquals(holder, it.holder) }
        assertEquals(39, outcomes.count { it is ClaimOutcome.HeldBy })
    }

    @Test
    fun `a claim whose answer was lost recognises its own write on the retry and wins`() = runTest {
        val valkey = FakeValkey(clock())
        val keys = LostAnswers(valkey.keys("net"), lost = 1)
        val outcome = ValkeyClaims(keys, "lobby", clock()).claim("vote:steve:1", 1.minutes, hold = 10.seconds)
        assertInstanceOf(ClaimOutcome.Won::class.java, outcome)
        val other = ValkeyClaims(valkey.keys("net"), "survival").claim("vote:steve:1", 1.minutes)
        assertEquals("lobby", assertInstanceOf(ClaimOutcome.HeldBy::class.java, other).holder)
    }

    @Test
    fun `a claim unanswered through its hold is unavailable and leaves the key free for the next`() = runTest {
        val valkey = FakeValkey(clock())
        val keys = LostAnswers(valkey.keys("net"), lost = Int.MAX_VALUE)
        val outcome = ValkeyClaims(keys, "lobby", clock()).claim("vote:steve:1", 1.minutes, hold = 5.seconds)
        assertInstanceOf(SculkFailure.Timeout::class.java, assertInstanceOf(ClaimOutcome.Unavailable::class.java, outcome).failure)
        assertTrue(testScheduler.currentTime >= 5_000)
        assertTrue(valkey.entries().isEmpty(), "the write that landed was taken back")
        val next = ValkeyClaims(valkey.keys("net"), "survival").claim("vote:steve:1", 1.minutes)
        assertInstanceOf(ClaimOutcome.Won::class.java, next)
    }

    @Test
    fun `without a hold one failure is unavailable at once`() = runTest {
        val valkey = FakeValkey()
        valkey.faults.timeOutNext(matching = "claim net:vote:steve:1")
        val outcome = ValkeyClaims(valkey.keys("net"), "lobby").claim("vote:steve:1", 1.minutes)
        assertInstanceOf(ClaimOutcome.Unavailable::class.java, outcome)
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `a claim cancelled while it waits for Valkey takes back what it may have written`() = runTest {
        val valkey = FakeValkey(clock())
        val keys = LostAnswers(valkey.keys("net"), lost = Int.MAX_VALUE)
        val claiming = launch { ValkeyClaims(keys, "lobby", clock()).claim("vote:steve:1", 1.minutes, hold = 1.minutes) }
        runCurrent()
        assertEquals(1, valkey.entries().size)
        advanceTimeBy(1.seconds)
        claiming.cancelAndJoin()
        assertTrue(valkey.entries().isEmpty())
    }

    @Test
    fun `a release frees only the claim it was given`() = runTest {
        val valkey = FakeValkey(clock())
        val lobby = ValkeyClaims(valkey.keys("net"), "lobby", clock())
        val won = assertInstanceOf(ClaimOutcome.Won::class.java, lobby.claim("party:1", 2.seconds))
        advanceTimeBy(3.seconds)
        val survival = ValkeyClaims(valkey.keys("net"), "survival", clock())
        assertInstanceOf(ClaimOutcome.Won::class.java, survival.claim("party:1", 2.seconds))
        assertFalse(lobby.release(won).getOrThrow(), "the expired claim does not free its successor's")
        assertEquals("survival", ValkeyClaims.holderOf(valkey.entries().getValue("net:party:1")))
    }

    @Test
    fun `a key written by something other than a claim is held by no one in particular`() = runTest {
        val valkey = FakeValkey()
        valkey.keys("net").setIfAbsent("vote:steve:1", "paid").getOrThrow()
        val outcome = ValkeyClaims(valkey.keys("net"), "lobby").claim("vote:steve:1", null)
        assertNull(assertInstanceOf(ClaimOutcome.HeldBy::class.java, outcome).holder)
        assertNull(valkey.timeToLive("net:vote:steve:1"), "setIfAbsent without a ttl never expires")
    }

    @Test
    fun `holders and times that cannot work are refused`() = runTest {
        val keys = FakeValkey().keys("net")
        assertThrows<IllegalArgumentException> { ValkeyClaims(keys, " ") }
        assertThrows<IllegalArgumentException> { ValkeyClaims(keys, "x".repeat(ValkeyClaims.MAX_HOLDER + 1)) }
        assertThrows<IllegalArgumentException> { ValkeyClaims(keys, "lobby").claim("a", Duration.ZERO) }
        assertThrows<IllegalArgumentException> { ValkeyClaims(keys, "lobby").claim("a", 1.seconds, hold = Duration.INFINITE) }
        assertInstanceOf(ClaimOutcome.Unavailable::class.java, ValkeyClaims(keys, "lobby").claim("", 1.seconds))
    }
}
