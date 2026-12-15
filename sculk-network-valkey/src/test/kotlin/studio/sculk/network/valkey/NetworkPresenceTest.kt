package studio.sculk.network.valkey

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.serializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.network.MessageType
import studio.sculk.testkit.FakeExecutor
import studio.sculk.testkit.FakeNetwork
import studio.sculk.time.SculkClock
import studio.sculk.valkey.testing.FakeValkey
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class NetworkPresenceTest {
    private val steve = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val alex = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val greeting = MessageType("test:greeting", String.serializer())

    private fun TestScope.clock(): SculkClock = object : SculkClock {
        override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)

        override fun monotonicNanos(): Long = testScheduler.currentTime * 1_000_000
    }

    private class Servers(val valkey: FakeValkey, val network: FakeNetwork, val lobby: NetworkPresence, val survival: NetworkPresence)

    private fun TestScope.servers(): Servers {
        val valkey = FakeValkey(clock())
        val network = FakeNetwork(backgroundScope)
        val renewals = StandardTestDispatcher(testScheduler)
        return Servers(
            valkey,
            network,
            NetworkPresence(network.node("lobby"), valkey.keys("net"), 30.seconds, renewals),
            NetworkPresence(network.node("survival"), valkey.keys("net"), 30.seconds, renewals),
        )
    }

    @Test
    fun `a player is on the server they joined last, whatever order the old server notices they left`() = runTest {
        val servers = servers()
        servers.lobby.joined(steve).getOrThrow()
        assertEquals("lobby", servers.survival.serverOf(steve).getOrThrow())

        servers.survival.joined(steve).getOrThrow()
        assertFalse(servers.lobby.left(steve).getOrThrow(), "the lobby's late quit leaves the survival record alone")
        assertEquals("survival", servers.lobby.serverOf(steve).getOrThrow())

        assertTrue(servers.survival.left(steve).getOrThrow())
        assertNull(servers.lobby.serverOf(steve).getOrThrow())
    }

    @Test
    fun `a message for a player reaches the server they are on and nothing is sent for a player on none`() = runTest {
        val servers = servers()
        val received = CopyOnWriteArrayList<String>()
        servers.network.node("survival").listen(greeting, ExecutionContext.Async) { from, message -> received += "$from:$message" }
        servers.survival.joined(steve).getOrThrow()

        assertEquals("survival", servers.lobby.sendToPlayer(steve, greeting, "hello").getOrThrow())
        assertNull(servers.lobby.sendToPlayer(alex, greeting, "hello").getOrThrow())
        runCurrent()
        assertEquals(listOf("lobby:hello"), received)
    }

    @Test
    fun `a crashed server's players are gone after the ttl while renewed ones stay`() = runTest {
        val servers = servers()
        servers.lobby.joined(steve).getOrThrow()
        servers.survival.joined(alex).getOrThrow()
        repeat(3) {
            advanceTimeBy(20.seconds)
            servers.survival.renew(listOf(alex)).getOrThrow()
        }
        assertNull(servers.survival.serverOf(steve).getOrThrow(), "the lobby stopped renewing")
        assertEquals("survival", servers.lobby.serverOf(alex).getOrThrow())
    }

    @Test
    fun `a renewal records an expired player again but never takes one another server holds`() = runTest {
        val servers = servers()
        servers.lobby.renew(listOf(steve)).getOrThrow()
        assertEquals("lobby", servers.lobby.serverOf(steve).getOrThrow())

        servers.survival.joined(steve).getOrThrow()
        servers.lobby.renew(listOf(steve)).getOrThrow()
        assertEquals("survival", servers.lobby.serverOf(steve).getOrThrow())
    }

    @Test
    fun `keepAlive renews every third of the ttl and reports a failed renewal`() = runTest {
        val servers = servers()
        val failures = CopyOnWriteArrayList<Throwable>()
        val scope = SculkScope.root("plugin", FakeExecutor()) { failures += it }
        try {
            servers.lobby.joined(steve).getOrThrow()
            val alive = servers.lobby.keepAlive(scope) { listOf(steve) }
            advanceTimeBy(61.seconds)
            assertEquals("lobby", servers.survival.serverOf(steve).getOrThrow())
            assertTrue(failures.isEmpty(), failures.toString())

            servers.valkey.faults.failNext(SculkFailure.Closed("Valkey"), matching = "expire net:presence:$steve if unchanged")
            advanceTimeBy(10.seconds)
            val reported = assertInstanceOf(SculkFailureException::class.java, failures.single())
            assertInstanceOf(SculkFailure.Closed::class.java, reported.failure)
            assertEquals("lobby", servers.survival.serverOf(steve).getOrThrow(), "the record of the last renewal still lives")

            alive.close()
            advanceTimeBy(31.seconds)
            assertNull(servers.survival.serverOf(steve).getOrThrow(), "no renewals once closed")
        } finally {
            scope.close()
        }
    }

    @Test
    fun `a ttl too short to renew is refused`() = runTest {
        val servers = servers()
        assertThrows<IllegalArgumentException> { NetworkPresence(servers.network.node("x"), servers.valkey.keys("net"), 1.seconds) }
        assertInstanceOf(NetworkPresence::class.java, NetworkPresence(servers.network.node("y"), servers.valkey.keys("net")))
    }
}
