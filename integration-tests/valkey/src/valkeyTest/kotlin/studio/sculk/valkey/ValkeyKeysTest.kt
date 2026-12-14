package studio.sculk.valkey

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The commands and locks of sculk-valkey on a real Valkey, with each server its own connection. */
class ValkeyKeysTest {
    private val first = Valkey.connection()
    private val second = Valkey.connection()
    private val prefix = "keys-${System.nanoTime()}"

    @AfterEach
    fun close() {
        first.first.close()
        second.first.close()
    }

    private fun keys(server: Pair<SculkScope, ValkeyConnection>): ValkeyKeys =
        runBlocking { ValkeyKeys.open(server.first, server.second, prefix).getOrThrow() }

    private fun real(block: suspend CoroutineScope.() -> Unit) = runBlocking { withContext(Dispatchers.Default, block) }

    @Test
    fun `of two servers racing to claim one key exactly one wins and the claim expires`() = real {
        val servers = List(2) { index -> keys(if (index == 0) first else second) }

        val wins = (1..20).map { attempt ->
            servers.map { keys -> async { keys.setIfAbsent("vote:$attempt", "claimed", 1.seconds).getOrThrow() } }.awaitAll()
        }

        assertTrue(wins.all { it.count { won -> won } == 1 }, wins.toString())
        delay(1_200.milliseconds)
        assertNull(servers[1].find("vote:1").getOrThrow())
    }

    @Test
    fun `compare and delete and compare and expire act only on the value given`() = real {
        val keys = keys(first)
        keys.set("claim", "mine").getOrThrow()

        assertFalse(keys.compareAndDelete("claim", "theirs").getOrThrow())
        assertFalse(keys.compareAndExpire("claim", "theirs", 1.seconds).getOrThrow())
        assertTrue(keys.compareAndExpire("claim", "mine", 1.seconds).getOrThrow())
        assertTrue(keys.compareAndDelete("claim", "mine").getOrThrow())
        assertNull(keys.find("claim").getOrThrow())
    }

    @Test
    fun `increment counts within a window that starts with its first increment`() = real {
        val keys = keys(first)

        assertEquals(1L, keys.increment("rate", ttl = 1.seconds).getOrThrow())
        assertEquals(6L, keys.increment("rate", by = 5, ttl = 1.seconds).getOrThrow())
        delay(1_200.milliseconds)
        assertEquals(1L, keys.increment("rate", ttl = 1.seconds).getOrThrow())

        keys.set("name", "steve").getOrThrow()
        assertInstanceOf(SculkFailure.OperationFailed::class.java, keys.increment("name"))
    }

    @Test
    fun `a lock has one holder across servers, outlives its lease while renewed and is free once released`() = real {
        val lobby = ValkeyLocks(keys(first))
        val survival = ValkeyLocks(keys(second))
        val held = checkNotNull(lobby.tryLock("player:steve", 1.seconds, first.first).getOrThrow())

        delay(2_500.milliseconds)

        assertTrue(held.isHeld)
        assertNull(survival.tryLock("player:steve", 1.seconds, second.first).getOrThrow())
        assertTrue(held.release().getOrThrow())
        assertEquals("ran", survival.withLock("player:steve", 1.seconds, wait = 1.seconds) { "ran" }.getOrThrow())
    }

    @Test
    fun `a lock taken over after its lease ran out is never released by its old holder`() = real {
        val keys = keys(first)
        val lobby = ValkeyLocks(keys)
        val held = checkNotNull(lobby.tryLock("payout", 1.seconds, first.first).getOrThrow())
        // Another holder took the key, as after a lease that ran out unnoticed.
        keys.set("lock:payout", "successor").getOrThrow()

        assertFalse(held.release().getOrThrow())
        assertEquals("successor", keys.find("lock:payout").getOrThrow())
    }
}
