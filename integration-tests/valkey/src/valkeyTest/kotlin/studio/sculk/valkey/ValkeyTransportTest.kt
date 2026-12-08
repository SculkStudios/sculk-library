// The suite reads the connection's Lettuce client to check the limits it applied.
@file:OptIn(SculkInternal::class)

package studio.sculk.valkey

import io.lettuce.core.ClientOptions
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkInternal
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.execution.ExecutionContext
import studio.sculk.getOrThrow
import studio.sculk.network.MessageType
import studio.sculk.network.Network
import studio.sculk.network.NetworkFailure
import studio.sculk.network.NetworkSettings
import studio.sculk.network.RequestType
import studio.sculk.network.valkey.ValkeyTransport
import studio.sculk.testkit.FakeRuntime
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

@Serializable
data class Shout(val text: String)

@Serializable
data class Ping(val sent: Long)

@Serializable
data class Pong(val sent: Long, val by: String)

/** Nodes with nobody online talk through a real Valkey, as plugin messaging cannot. */
class ValkeyTransportTest {
    private val connection = Valkey.connection()
    private val valkey = connection.second
    private val prefix = "net-${System.nanoTime()}"
    private val runtimes = CopyOnWriteArrayList<FakeRuntime>()
    private val shout = MessageType("test:shout", Shout.serializer())
    private val ping = RequestType("test:ping", Ping.serializer(), Pong.serializer())

    private fun node(name: String): Network = open(name).getOrThrow()

    private fun open(name: String): SculkResult<Network> {
        val runtime = FakeRuntime(name, if (name == Network.PROXY) FakeRuntime.velocity() else FakeRuntime.paper()).also { it.start() }
        runtimes += runtime
        return await(runtime) {
            Network.open(
                runtime.scope,
                NetworkSettings(name, Secret("a-shared-secret-of-at-least-thirty-two-bytes")),
                ValkeyTransport(valkey, prefix),
                runtime.log,
            )
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> await(runtime: FakeRuntime, block: suspend () -> T): T {
        val result = runtime.scope.async { block() }
        tickUntil { result.isCompleted }
        return result.getCompleted()
    }

    private fun tickUntil(done: () -> Boolean) {
        val deadline = System.nanoTime() + 10.seconds.inWholeNanoseconds
        while (!done()) {
            check(System.nanoTime() < deadline) { "The condition did not hold within 10 seconds." }
            runtimes.forEach { it.executor.tick() }
            if (!done()) Thread.sleep(2)
        }
    }

    private fun runtimeOf(network: Network) = runtimes.first { it.name == network.node }

    @AfterEach
    fun close() {
        runtimes.forEach { it.close() }
        connection.first.close()
    }

    @Test
    fun `nodes with no players online exchange typed messages and requests`() {
        val proxy = node(Network.PROXY)
        val lobby = node("lobby")
        val heard = CopyOnWriteArrayList<String>()
        lobby.listen(shout, ExecutionContext.Global) { from, message -> heard += "$from:${message.text}" }
        proxy.respond(ping, ExecutionContext.Async) { from, request -> SculkResult.success(Pong(request.sent, "proxy for $from")) }

        assertTrue(proxy.carrier("lobby").isAvailable)
        assertEquals(SculkResult.ok(), await(runtimeOf(proxy)) { proxy.send("lobby", shout, Shout("restart in 5")) })
        val answer = await(runtimeOf(lobby)) { lobby.request(Network.PROXY, ping, Ping(7)) }
        tickUntil { heard.isNotEmpty() }

        assertEquals(listOf("proxy:restart in 5"), heard.toList())
        assertEquals(SculkResult.success(Pong(7, "proxy for lobby")), answer)
    }

    @Test
    fun `a second node under a running node's name is refused, and the name is free again once the first closes`() {
        val proxy = node(Network.PROXY)
        val first = node("lobby")
        val heard = CopyOnWriteArrayList<String>()
        first.listen(shout, ExecutionContext.Async) { _, message -> heard += message.text }

        val second = open("lobby")
        await(runtimeOf(proxy)) { proxy.send("lobby", shout, Shout("once")) }
        tickUntil { heard.isNotEmpty() }
        first.close()
        val replacement = open("lobby")

        assertInstanceOf(SculkFailure.InvalidInput::class.java, second)
        assertEquals(listOf("once"), heard.toList())
        assertInstanceOf(SculkResult.Success::class.java, replacement)
    }

    @Test
    fun `a transport uses the limits of the connection it was given`() {
        node("lobby")
        val (ownScope, own) = Valkey.connection(Valkey.settings(requestQueueSize = 50))

        val runtime = FakeRuntime("survival", FakeRuntime.paper()).also { it.start() }
        runtimes += runtime
        await(runtime) {
            Network.open(
                runtime.scope,
                NetworkSettings("survival", Secret("a-shared-secret-of-at-least-thirty-two-bytes")),
                ValkeyTransport(own, "$prefix-own"),
                runtime.log,
            )
                .getOrThrow()
        }

        assertEquals(10_000, valkey.client.options.requestQueueSize)
        assertEquals(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS, valkey.client.options.disconnectedBehavior)
        assertEquals(50, own.client.options.requestQueueSize)
        assertTrue(own.client.options.timeoutOptions.isTimeoutCommands)
        runtime.close()
        ownScope.close()
    }

    @Test
    fun `a broadcast reaches every other node and a node nobody runs reports no carrier`() {
        val proxy = node(Network.PROXY)
        val lobby = node("lobby")
        val survival = node("survival")
        val heard = CopyOnWriteArrayList<String>()
        listOf(proxy, lobby, survival).forEach { network ->
            network.listen(shout, ExecutionContext.Async) { from, message -> heard += "${network.node}<-$from:${message.text}" }
        }
        await(runtimeOf(lobby)) { lobby.broadcast(shout, Shout("hi")) }
        val missing = await(runtimeOf(proxy)) { proxy.send("creative", shout, Shout("anyone?")) }
        tickUntil { heard.size == 2 }
        runtimes.forEach { it.executor.tick(5) }

        assertEquals(setOf("proxy<-lobby:hi", "survival<-lobby:hi"), heard.toSet())
        assertEquals(2, heard.size)
        assertInstanceOf(NetworkFailure.NoCarrier::class.java, missing)
    }
}
