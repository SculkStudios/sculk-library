@file:OptIn(SculkExperimental::class, ExperimentalCoroutinesApi::class)

package studio.sculk.testkit

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.PairSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.capability.Capability
import studio.sculk.execution.ExecutionContext
import studio.sculk.network.MessageType
import studio.sculk.network.Network
import studio.sculk.network.NetworkFailure
import studio.sculk.network.RequestType
import kotlin.time.Duration.Companion.seconds

private val ANNOUNCE = MessageType("test:announce", String.serializer())
private val DEPOSIT = RequestType("test:deposit", PairSerializer(String.serializer(), Long.serializer()), Long.serializer())

/** What a plugin would write: coins kept on one server, deposited into from the others. */
private class Bank(private val network: Network) {
    val balances = HashMap<String, Long>()

    fun serve() = network.respond(DEPOSIT, ExecutionContext.Async) { _, (player, coins) ->
        val balance = (balances[player] ?: 0) + coins
        balances[player] = balance
        SculkResult.success(balance)
    }
}

class FakeNetworkTest {
    @Test
    fun `a message sent from one node reaches the listener of another with the sender's name`() = runTest {
        val network = FakeNetwork(backgroundScope)
        val heard = mutableListOf<String>()
        network.node("lobby").listen(ANNOUNCE, ExecutionContext.Global) { from, text -> heard += "$from:$text" }

        assertEquals(SculkResult.ok(), network.node(Network.PROXY).send("lobby", ANNOUNCE, "restart soon"))
        runCurrent()

        assertEquals(listOf("proxy:restart soon"), heard)
        assertEquals(1, network.node("lobby").stats().received)
    }

    @Test
    fun `a plugin's responder is tested through a request from another node`() = runTest {
        val network = FakeNetwork(backgroundScope)
        Bank(network.node("bank")).serve()
        val survival = network.node("survival")

        assertEquals(SculkResult.success(5L), survival.request("bank", DEPOSIT, "Steve" to 5L))
        assertEquals(SculkResult.success(12L), survival.request("bank", DEPOSIT, "Steve" to 7L))
    }

    @Test
    fun `a retry with the same idempotency key gets the first answer and never runs the handler twice`() = runTest {
        val network = FakeNetwork(backgroundScope)
        val bank = Bank(network.node("bank")).also { it.serve() }
        val survival = network.node("survival")

        val first = survival.request("bank", DEPOSIT, "Steve" to 5L, idempotencyKey = "deposit-1")
        val retry = survival.request("bank", DEPOSIT, "Steve" to 5L, idempotencyKey = "deposit-1")
        val other = network.node("creative").request("bank", DEPOSIT, "Steve" to 5L, idempotencyKey = "deposit-1")

        assertEquals(SculkResult.success(5L), first)
        assertEquals(first, retry)
        assertEquals(SculkResult.success(10L), other)
        assertEquals(10L, bank.balances["Steve"])
    }

    @Test
    fun `a disconnected node has no carrier and a send to or from it fails instead of queueing`() = runTest {
        val network = FakeNetwork(backgroundScope)
        val heard = mutableListOf<String>()
        network.node("lobby").listen(ANNOUNCE, ExecutionContext.Global) { _, text -> heard += text }
        val proxy = network.node(Network.PROXY)
        network.disconnect("lobby")

        assertInstanceOf(Capability.Unavailable::class.java, proxy.carrier("lobby"))
        assertInstanceOf(NetworkFailure.NoCarrier::class.java, proxy.send("lobby", ANNOUNCE, "anyone?"))
        assertInstanceOf(NetworkFailure.NoCarrier::class.java, network.node("lobby").send(Network.PROXY, ANNOUNCE, "hello"))
        assertInstanceOf(NetworkFailure.NoCarrier::class.java, proxy.send("unknown", ANNOUNCE, "hello"))
        network.connect("lobby")
        runCurrent()

        assertTrue(heard.isEmpty())
        assertTrue(proxy.carrier("lobby").isAvailable)
    }

    @Test
    fun `messages from one sender reach a listener one at a time in the order sent`() = runTest {
        val network = FakeNetwork(backgroundScope)
        val events = mutableListOf<String>()
        network.node("lobby").listen(ANNOUNCE, ExecutionContext.Async) { _, text ->
            events += "start $text"
            delay(1.seconds)
            events += "end $text"
        }
        val proxy = network.node(Network.PROXY)
        listOf("a", "b", "c").forEach { proxy.send("lobby", ANNOUNCE, it) }
        advanceTimeBy(10.seconds)

        assertEquals(listOf("start a", "end a", "start b", "end b", "start c", "end c"), events)
    }

    @Test
    fun `a broadcast reaches every other connected node once and never its sender`() = runTest {
        val network = FakeNetwork(backgroundScope)
        val heard = mutableListOf<String>()
        listOf("lobby", "survival", "creative", Network.PROXY).forEach { name ->
            val context = if (name == Network.PROXY) ExecutionContext.Proxy else ExecutionContext.Global
            network.node(name).listen(ANNOUNCE, context) { _, text -> heard += "$name:$text" }
        }
        network.disconnect("creative")

        assertEquals(SculkResult.ok(), network.node(Network.PROXY).broadcast(ANNOUNCE, "maintenance"))
        runCurrent()

        assertEquals(setOf("lobby:maintenance", "survival:maintenance"), heard.toSet())
        assertEquals(2, heard.size)
    }

    @Test
    fun `a request reports a missing responder, a failed responder and a timeout as distinct failures`() = runTest {
        val network = FakeNetwork(backgroundScope)
        val bank = network.node("bank")
        val survival = network.node("survival")
        assertInstanceOf(NetworkFailure.NoResponder::class.java, survival.request("bank", DEPOSIT, "Steve" to 1L))

        val handle = bank.respond(DEPOSIT, ExecutionContext.Async) { _, _ -> SculkFailure.InvalidInput("coins", "positive", "-1") }
        assertInstanceOf(NetworkFailure.Remote::class.java, survival.request("bank", DEPOSIT, "Steve" to -1L))
        handle.close()

        bank.respond(DEPOSIT, ExecutionContext.Async) { _, (_, coins) ->
            delay(10.seconds)
            SculkResult.success(coins)
        }
        assertInstanceOf(SculkFailure.Timeout::class.java, survival.request("bank", DEPOSIT, "Steve" to 1L, timeout = 2.seconds))
    }

    @Test
    fun `a responder past the requester's deadline runs to the end instead of being cut off`() = runTest {
        val network = FakeNetwork(backgroundScope)
        var finished = false
        network.node("bank").respond(DEPOSIT, ExecutionContext.Async) { _, (_, coins) ->
            delay(5.seconds)
            finished = true
            SculkResult.success(coins)
        }

        val answer = network.node("survival").request("bank", DEPOSIT, "Steve" to 1L, timeout = 1.seconds)
        advanceTimeBy(10.seconds)

        assertInstanceOf(SculkFailure.Timeout::class.java, answer)
        assertTrue(finished)
    }

    @Test
    fun `a handler that throws is kept and the next message still runs`() = runTest {
        val network = FakeNetwork(backgroundScope)
        val heard = mutableListOf<String>()
        network.node("lobby").listen(ANNOUNCE, ExecutionContext.Global) { _, text ->
            check(text != "bad") { "refused $text" }
            heard += text
        }
        val proxy = network.node(Network.PROXY)
        proxy.send("lobby", ANNOUNCE, "bad")
        proxy.send("lobby", ANNOUNCE, "good")
        runCurrent()

        assertEquals(listOf("good"), heard)
        assertEquals("refused bad", network.failures.single().message)
    }

    @Test
    fun `the fake refuses a context the node could not run in, a second handler and a message above the limit`() = runTest {
        val network = FakeNetwork(backgroundScope, maxPayload = 16)
        val lobby = network.node("lobby")
        assertThrows<IllegalArgumentException> { lobby.listen(ANNOUNCE, ExecutionContext.Proxy) { _, _ -> } }
        assertThrows<IllegalArgumentException> { network.node(Network.PROXY).listen(ANNOUNCE, ExecutionContext.Global) { _, _ -> } }
        lobby.listen(ANNOUNCE, ExecutionContext.Global) { _, _ -> }
        assertThrows<IllegalStateException> { lobby.listen(ANNOUNCE, ExecutionContext.Global) { _, _ -> } }
        assertThrows<IllegalArgumentException> { network.node("not a node name") }

        assertInstanceOf(NetworkFailure.TooLarge::class.java, network.node(Network.PROXY).send("lobby", ANNOUNCE, "x".repeat(32)))
        assertEquals(1, network.node(Network.PROXY).stats().oversized)
    }

    @Test
    fun `closing a node fails a request still waiting and later sends`() = runTest {
        val network = FakeNetwork(backgroundScope)
        network.node("bank").respond(DEPOSIT, ExecutionContext.Async) { _, (_, coins) ->
            delay(10.seconds)
            SculkResult.success(coins)
        }
        val survival = network.node("survival")
        val waiting = async { survival.request("bank", DEPOSIT, "Steve" to 1L) }
        runCurrent()
        survival.close()

        assertInstanceOf(SculkFailure.Closed::class.java, waiting.await())
        assertInstanceOf(SculkFailure.Closed::class.java, survival.send("bank", ANNOUNCE, "hello"))
        assertFalse(survival.carrier("bank").isAvailable)
    }

    @Test
    fun `a dropped message is reported as sent and never reaches the listener`() = runTest {
        val network = FakeNetwork(backgroundScope)
        val heard = mutableListOf<String>()
        network.node("lobby").listen(ANNOUNCE, ExecutionContext.Global) { _, text -> heard += text }
        network.faults.dropNext(matching = "send test:announce")

        val proxy = network.node(Network.PROXY)
        assertEquals(SculkResult.ok(), proxy.send("lobby", ANNOUNCE, "lost"))
        assertEquals(SculkResult.ok(), proxy.send("lobby", ANNOUNCE, "kept"))
        runCurrent()

        assertEquals(listOf("kept"), heard)
        assertEquals(0, network.faults.pending)
    }

    @Test
    fun `a dropped answer leaves the handler's change made and the requester timed out, so a retry must be idempotent`() = runTest {
        val network = FakeNetwork(backgroundScope)
        val bank = Bank(network.node("bank")).also { it.serve() }
        network.faults.dropNext(matching = "request test:deposit")
        val survival = network.node("survival")

        val lost = survival.request("bank", DEPOSIT, "Steve" to 5L, idempotencyKey = "deposit-1")
        val retry = survival.request("bank", DEPOSIT, "Steve" to 5L, idempotencyKey = "deposit-1")

        assertInstanceOf(SculkFailure.Timeout::class.java, lost)
        assertEquals(SculkResult.success(5L), retry)
        assertEquals(5L, bank.balances["Steve"])
    }

    @Test
    fun `a timed-out request never reaches the responder and a failed one returns the failure given`() = runTest {
        val network = FakeNetwork(backgroundScope)
        val bank = Bank(network.node("bank")).also { it.serve() }
        val survival = network.node("survival")
        val refused = NetworkFailure.NoCarrier("bank", "the proxy restarted")
        network.faults.timeOutNext()
        network.faults.failNext(refused)

        assertInstanceOf(SculkFailure.Timeout::class.java, survival.request("bank", DEPOSIT, "Steve" to 5L))
        assertEquals(refused, survival.request("bank", DEPOSIT, "Steve" to 5L))
        assertEquals(emptyMap<String, Long>(), bank.balances)
        assertEquals(SculkResult.success(5L), survival.request("bank", DEPOSIT, "Steve" to 5L))
    }
}
