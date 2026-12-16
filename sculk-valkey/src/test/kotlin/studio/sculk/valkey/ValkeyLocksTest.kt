package studio.sculk.valkey

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import studio.sculk.time.SculkClock
import studio.sculk.valkey.testing.FakeValkey
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ValkeyLocksTest {
    private val failures = CopyOnWriteArrayList<Throwable>()
    private val scope = SculkScope.root("plugin", FakeExecutor()) { failures += it }

    @AfterEach
    fun close() = scope.close()

    // The scope's renewals run on the test's scheduler forever, so every test ends by closing it.
    private fun test(block: suspend TestScope.() -> Unit) = runTest {
        try {
            block()
        } finally {
            scope.close()
        }
    }

    /** A clock on the test's virtual time, so leases, renewals and waits all move with advanceTimeBy. */
    private fun TestScope.clock(): SculkClock = object : SculkClock {
        override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)

        override fun monotonicNanos(): Long = testScheduler.currentTime * 1_000_000
    }

    private class Servers(val valkey: FakeValkey, val lobby: ValkeyLocks, val survival: ValkeyLocks)

    private fun TestScope.servers(): Servers {
        val clock = clock()
        val valkey = FakeValkey(clock)
        val renewals = StandardTestDispatcher(testScheduler)
        return Servers(
            valkey,
            ValkeyLocks(valkey.keys("net"), clock, renewals),
            ValkeyLocks(valkey.keys("net"), clock, renewals),
        )
    }

    @Test
    fun `a lock has one holder at a time and is free again once released`() = test {
        val servers = servers()
        val held = checkNotNull(servers.lobby.tryLock("player:steve", 3.seconds, scope).getOrThrow())

        assertNull(servers.survival.tryLock("player:steve", 3.seconds, scope).getOrThrow())
        assertTrue(held.release().getOrThrow())
        assertFalse(held.isHeld)
        assertNotNull(servers.survival.tryLock("player:steve", 3.seconds, scope).getOrThrow())
    }

    @Test
    fun `a held lock is renewed and outlives its lease`() = test {
        val servers = servers()
        val held = checkNotNull(servers.lobby.tryLock("player:steve", 3.seconds, scope).getOrThrow())

        advanceTimeBy(30.seconds)
        runCurrent()

        assertTrue(held.isHeld)
        assertNull(servers.survival.tryLock("player:steve", 3.seconds, scope).getOrThrow())
        assertTrue(failures.isEmpty(), failures.toString())
    }

    @Test
    fun `a lock whose holder stopped renewing is free after its lease`() = test {
        val servers = servers()
        // A holder that crashed: its key is there, and nobody renews it.
        servers.valkey.keys("net").set("lock:player:steve", "crashed", 3.seconds).getOrThrow()

        val taken = servers.survival.withLock("player:steve", 3.seconds, wait = 10.seconds) { testScheduler.currentTime }

        assertTrue(taken.getOrThrow() in 3_000L..3_200L, taken.toString())
    }

    @Test
    fun `withLock waits for the holder and fails with a timeout when it never lets go`() = test {
        val servers = servers()
        val held = checkNotNull(servers.lobby.tryLock("shop", 3.seconds, scope).getOrThrow())

        assertInstanceOf(SculkFailure.Timeout::class.java, servers.survival.withLock("shop", 3.seconds, wait = 1.seconds) { })

        launch {
            delay(2.seconds)
            held.release()
        }
        assertEquals("bought", servers.survival.withLock("shop", 3.seconds, wait = 5.seconds) { "bought" }.getOrThrow())
        assertTrue(servers.valkey.entries().isEmpty(), "withLock released the lock: ${servers.valkey.entries()}")
    }

    @Test
    fun `a lock lost while its block runs cancels the block and never deletes the new holder's key`() = test {
        val servers = servers()
        val thief = servers.valkey.keys("net")
        launch {
            delay(500.milliseconds)
            // Another holder took the key, as after a lease that ran out unnoticed.
            thief.set("lock:payout", "successor").getOrThrow()
        }
        var finished = false

        val result = servers.lobby.withLock("payout", 3.seconds, wait = 0.seconds) {
            delay(10.seconds)
            finished = true
        }

        assertInstanceOf(SculkFailure.OperationFailed::class.java, result)
        assertFalse(finished)
        assertEquals("successor", servers.valkey.entries()["net:lock:payout"])
    }

    @Test
    fun `a lock whose renewals fail for a whole lease is lost and the scope hears of it`() = test {
        val servers = servers()
        val held = checkNotNull(servers.lobby.tryLock("player:alex", 3.seconds, scope).getOrThrow())
        servers.valkey.faults.timeOutNext(times = 100, matching = "expire")

        advanceTimeBy(4.seconds)
        runCurrent()

        assertFalse(held.isHeld)
        assertEquals(1, failures.size, failures.toString())
        assertInstanceOf(SculkFailure.OperationFailed::class.java, (failures.single() as SculkFailureException).failure)
    }

    @Test
    fun `what the block throws reaches the caller after the lock is released`() = test {
        val servers = servers()

        assertThrows<IllegalStateException> {
            servers.lobby.withLock("payout", 3.seconds, wait = 0.seconds) { throw IllegalStateException("broken reward") }
        }

        assertTrue(servers.valkey.entries().isEmpty())
    }

    @Test
    fun `closing the scope releases the locks it owns`() = test {
        val servers = servers()
        assertNotNull(servers.lobby.tryLock("player:steve", 30.seconds, scope).getOrThrow())

        scope.close()

        // The release runs in the background, on real threads.
        withContext(Dispatchers.Default) {
            withTimeout(5.seconds) { while (servers.valkey.entries().isNotEmpty()) delay(10.milliseconds) }
        }
    }

    @Test
    fun `leases too short to renew and empty names are refused`() = test {
        val servers = servers()

        assertThrows<IllegalArgumentException> { servers.lobby.tryLock("a", 500.milliseconds, scope) }
        assertThrows<IllegalArgumentException> { servers.lobby.tryLock("", 3.seconds, scope) }
        assertThrows<IllegalArgumentException> { servers.lobby.withLock("a", 3.seconds, wait = (-1).seconds) { } }
    }

    @Test
    fun `a claim that reached Valkey but whose reply failed leaves the lock free`() = test {
        val servers = servers()
        val lobby = losingReplies(servers) { timedOut() }

        assertInstanceOf(SculkFailure.Timeout::class.java, lobby.tryLock("player:steve", 30.seconds, scope))

        assertTrue(servers.valkey.entries().isEmpty(), servers.valkey.entries().toString())
        assertNotNull(servers.survival.tryLock("player:steve", 30.seconds, scope).getOrThrow())
    }

    @Test
    fun `a claim cancelled after it reached Valkey leaves the lock free`() = test {
        val servers = servers()
        val lobby = losingReplies(servers) { awaitCancellation() }
        val claiming = launch { lobby.tryLock("player:steve", 30.seconds, scope) }
        runCurrent()
        assertEquals(1, servers.valkey.entries().size)

        claiming.cancelAndJoin()

        assertTrue(servers.valkey.entries().isEmpty(), servers.valkey.entries().toString())
    }

    @Test
    fun `a failed claim never deletes the lock another server holds`() = test {
        val servers = servers()
        val held = checkNotNull(servers.survival.tryLock("player:steve", 30.seconds, scope).getOrThrow())
        val lobby = losingReplies(servers) { timedOut() }

        assertInstanceOf(SculkFailure.Timeout::class.java, lobby.tryLock("player:steve", 30.seconds, scope))

        assertEquals(1, servers.valkey.entries().size)
        assertTrue(held.release().getOrThrow())
    }

    @Test
    fun `a claim answered after its lease ran out never runs the block`() = test {
        val servers = servers()
        val lobby = losingReplies(servers) {
            delay(4.seconds)
            SculkResult.success(true)
        }
        var ran = false

        val waiting = async { lobby.withLock("payout", 3.seconds, wait = 1.seconds) { ran = true } }
        advanceTimeBy(3_500.milliseconds)
        val successor = servers.survival.tryLock("payout", 30.seconds, scope).getOrThrow()

        assertNotNull(successor)
        assertInstanceOf(SculkFailure.Timeout::class.java, waiting.await())
        assertFalse(ran)
        assertEquals(1, servers.valkey.entries().size, "the successor's lock stays")
    }

    @Test
    fun `a claim is not counted on for the fraction of a millisecond Valkey does not keep`() = test {
        val servers = servers()
        var late = 0L
        val ticking = object : SculkClock by clock() {
            override fun monotonicNanos(): Long = testScheduler.currentTime * 1_000_000 + late
        }
        val keys = servers.valkey.keys("net")
        val slow = object : ValkeyKeys by keys {
            override suspend fun setIfAbsent(key: String, value: String, ttl: Duration?): SculkResult<Boolean> =
                keys.setIfAbsent(key, value, ttl).also { late = 1_000_500_000 }
        }
        val lobby = ValkeyLocks(slow, ticking, StandardTestDispatcher(testScheduler))
        assertNull(lobby.tryLock("payout", 1_000_900.microseconds, scope).getOrThrow())
    }

    @Test
    fun `a renewal confirmed only after the lease ran out loses the lock`() = test {
        val servers = servers()
        var late = 0L
        val ticking = object : SculkClock by clock() {
            override fun monotonicNanos(): Long = testScheduler.currentTime * 1_000_000 + late
        }
        val keys = servers.valkey.keys("net")
        val slow = object : ValkeyKeys by keys {
            override suspend fun compareAndExpire(key: String, expected: String, ttl: Duration): SculkResult<Boolean> =
                keys.compareAndExpire(key, expected, ttl).also { late = 2_500_000_000 }
        }
        val lobby = ValkeyLocks(slow, ticking, StandardTestDispatcher(testScheduler))
        val result = lobby.withLock("payout", 3.seconds, wait = 0.seconds) { delay(2.seconds) }
        assertInstanceOf(SculkFailure.OperationFailed::class.java, result)
    }

    @Test
    fun `a renewal that never answers loses the lock when its lease runs out`() = test {
        val servers = servers()
        val keys = servers.valkey.keys("net")
        val stalled = object : ValkeyKeys by keys {
            override suspend fun compareAndExpire(key: String, expected: String, ttl: Duration): SculkResult<Boolean> = awaitCancellation()
        }
        val lobby = ValkeyLocks(stalled, clock(), StandardTestDispatcher(testScheduler))
        var finished = false

        val result = lobby.withLock("payout", 3.seconds, wait = 0.seconds) {
            delay(10.seconds)
            finished = true
        }

        assertInstanceOf(SculkFailure.OperationFailed::class.java, result)
        assertFalse(finished)
        assertEquals(3_000L, testScheduler.currentTime)
    }

    @Test
    fun `a block that ends after its lock changed hands does not report success`() = test {
        val servers = servers()

        val result = servers.lobby.withLock("payout", 3.seconds, wait = 0.seconds) {
            servers.valkey.keys("net").set("lock:payout", "successor").getOrThrow()
        }

        assertInstanceOf(SculkFailure.OperationFailed::class.java, result)
        assertEquals("successor", servers.valkey.entries()["net:lock:payout"])
    }

    private fun timedOut(): SculkResult<Boolean> = SculkFailure.Timeout("'claim' on Valkey", 5.seconds)

    /** Locks on another server whose claims reach Valkey but whose replies are lost: [reply] answers in their place. */
    private fun TestScope.losingReplies(servers: Servers, reply: suspend () -> SculkResult<Boolean>): ValkeyLocks {
        val keys = servers.valkey.keys("net")
        val lossy = object : ValkeyKeys by keys {
            override suspend fun setIfAbsent(key: String, value: String, ttl: Duration?): SculkResult<Boolean> {
                keys.setIfAbsent(key, value, ttl).getOrThrow()
                return reply()
            }
        }
        return ValkeyLocks(lossy, clock(), StandardTestDispatcher(testScheduler))
    }
}
