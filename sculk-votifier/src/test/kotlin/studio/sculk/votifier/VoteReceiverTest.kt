package studio.sculk.votifier

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import studio.sculk.votifier.VoteRejection.Reason
import studio.sculk.votifier.testing.VotifierTester
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class VoteReceiverTest {
    private val executor = FakeExecutor()
    private val failures = CopyOnWriteArrayList<Throwable>()
    private val scope = SculkScope.root("plugin", executor) { failures += it }
    private val token = Secret("s3cr3t-token-for-tests")
    private val steve = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val votes = LinkedBlockingQueue<Vote>()
    private val rejections = LinkedBlockingQueue<VoteRejection>()

    @AfterEach
    fun closeScope() {
        scope.close()
    }

    private fun settings(
        tokens: Map<String, Secret> = mapOf("TopG" to token),
        limits: VoteReceiverLimits = VoteReceiverLimits(),
        acceptV1: Boolean = true,
        acceptV2: Boolean = true,
    ) = VoteReceiverSettings(
        port = 0,
        host = "127.0.0.1",
        keys = KEYS,
        tokens = tokens,
        acceptV1 = acceptV1,
        acceptV2 = acceptV2,
        limits = limits,
    )

    private fun open(settings: VoteReceiverSettings = settings()): VoteReceiver {
        val receiver = VoteReceiver.open(scope, settings, uniqueIds = { if (it == "Steve") steve else null }).getOrThrow()
        receiver.listen { votes += it }
        receiver.rejections.listen { rejections += it }
        return receiver
    }

    private fun nextVote(): Vote = checkNotNull(votes.poll(5, TimeUnit.SECONDS)) { "no vote arrived" }

    private fun nextRejection(): VoteRejection = checkNotNull(rejections.poll(5, TimeUnit.SECONDS)) { "no rejection arrived" }

    private fun eventually(done: () -> Boolean) {
        val deadline = System.nanoTime() + 5.seconds.inWholeNanoseconds
        while (!done() && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue(done())
    }

    @Test
    fun `a v1 vote encrypted with the receiver's public key reaches a listener with the voter's unique id`() {
        val receiver = open()

        VotifierTester.sendV1(receiver.address, KEYS.publicKey, "Steve", service = "PlanetMinecraft.com", timestamp = "1765713600")
            .getOrThrow()

        val vote = nextVote()
        assertEquals("Steve", vote.username)
        assertEquals("PlanetMinecraft.com", vote.service)
        assertEquals(steve, vote.uniqueId)
        assertEquals("127.0.0.1", vote.address)
        assertEquals("1765713600", vote.timestamp)
    }

    @Test
    fun `a v2 vote signed with the service's token is answered ok and reaches a listener`() {
        val receiver = open()

        val answer = VotifierTester.sendV2(receiver.address, token, "Alex", service = "TopG", timestamp = "1765713600")

        assertEquals(SculkResult.ok(), answer)
        val vote = nextVote()
        assertEquals("Alex", vote.username)
        assertEquals("TopG", vote.service)
        assertNull(vote.uniqueId)
        assertEquals("1765713600", vote.timestamp)
    }

    @Test
    fun `a v2 vote for a service without its own token is checked against the default token`() {
        val fallback = VoteReceiverSettings.generateToken()
        val receiver = open(settings(tokens = mapOf("TopG" to token, VoteReceiverSettings.DEFAULT_SERVICE to fallback)))

        VotifierTester.sendV2(receiver.address, fallback, "Alex", service = "MinecraftServers.org").getOrThrow()

        assertEquals("MinecraftServers.org", nextVote().service)
    }

    @Test
    fun `a v2 vote with the wrong token is answered with an error and reported as a bad signature`() {
        val receiver = open()

        val answer = VotifierTester.sendV2(receiver.address, Secret("not-the-token"), "Alex", service = "TopG")

        val failure = assertInstanceOf(SculkFailure.InvalidInput::class.java, answer)
        assertTrue(failure.received.startsWith("BAD_SIGNATURE"), failure.received)
        val rejection = nextRejection()
        assertEquals(Reason.BAD_SIGNATURE, rejection.reason)
        assertEquals(VotifierProtocol.V2, rejection.protocol)
        assertEquals("TopG", rejection.service)
        assertEquals(InetAddress.getLoopbackAddress(), rejection.remoteAddress)
        assertTrue(votes.isEmpty())
    }

    @Test
    fun `a v2 vote for a service with no token is refused when no default token is set`() {
        val receiver = open()

        VotifierTester.sendV2(receiver.address, token, "Alex", service = "Unknown")

        val rejection = nextRejection()
        assertEquals(Reason.UNKNOWN_SERVICE, rejection.reason)
        assertEquals("Unknown", rejection.service)
    }

    @Test
    fun `a v2 message answering another connection's challenge is refused`() {
        val receiver = open()

        val reply = Raw(receiver.address).use { raw ->
            raw.greeting()
            raw.send(VotifierWire.encodeV2("another-challenge", token, "TopG", "Alex", "127.0.0.1", "1"))
            raw.line()
        }

        assertTrue(reply.contains("\"status\":\"error\"") && reply.contains("BAD_CHALLENGE"), reply)
        assertEquals(Reason.BAD_CHALLENGE, nextRejection().reason)
    }

    @Test
    fun `a v1 block encrypted with another key is refused as a bad RSA block`() {
        val receiver = open()

        VotifierTester.sendV1(receiver.address, OTHER_KEYS.publicKey, "Steve").getOrThrow()

        val rejection = nextRejection()
        assertEquals(Reason.BAD_RSA_BLOCK, rejection.reason)
        assertEquals(VotifierProtocol.V1, rejection.protocol)
    }

    @Test
    fun `a v2 message longer than the limit is refused without reading it`() {
        val receiver = open()

        val reply = Raw(receiver.address).use { raw ->
            raw.greeting()
            raw.send(byteArrayOf(0x73, 0x3A, 0xEA.toByte(), 0x60))
            raw.line()
        }

        assertTrue(reply.contains("PAYLOAD_TOO_LARGE"), reply)
        assertEquals(Reason.PAYLOAD_TOO_LARGE, nextRejection().reason)
    }

    @Test
    fun `a v2 message that is not JSON is refused as malformed`() {
        val receiver = open()
        val junk = "{\"payload\": oops".toByteArray(StandardCharsets.UTF_8)

        Raw(receiver.address).use { raw ->
            raw.greeting()
            raw.send(byteArrayOf(0x73, 0x3A, 0, junk.size.toByte()) + junk)
            raw.line()
        }

        assertEquals(Reason.MALFORMED, nextRejection().reason)
    }

    @Test
    fun `a v1 vote cut short by the client is refused as malformed`() {
        val receiver = open()

        Raw(receiver.address).use { raw ->
            raw.greeting()
            raw.send(ByteArray(100) { 1 })
            raw.socket.shutdownOutput()
            raw.line()
        }

        assertEquals(Reason.MALFORMED, nextRejection().reason)
    }

    @Test
    fun `a connection that sends part of a vote and stalls is cut off at the read timeout`() {
        val receiver = open(settings(limits = VoteReceiverLimits(readTimeout = 300.milliseconds)))

        Raw(receiver.address).use { raw ->
            raw.greeting()
            raw.send(byteArrayOf(0x73, 0x3A, 0, 50, 1, 2))
            val rejection = nextRejection()
            assertEquals(Reason.TIMEOUT, rejection.reason)
            assertEquals(VotifierProtocol.V2, rejection.protocol)
        }
    }

    @Test
    fun `a connection that sends nothing and closes is neither a vote nor a rejection`() {
        val receiver = open()

        Raw(receiver.address).use { it.greeting() }
        VotifierTester.sendV2(receiver.address, token, "Alex", service = "TopG").getOrThrow()

        assertEquals("Alex", nextVote().username)
        assertTrue(rejections.isEmpty())
        assertEquals(0, receiver.health().rejected)
    }

    @Test
    fun `connections over the per-address limit are refused as rate limited`() {
        val receiver = open(settings(limits = VoteReceiverLimits(connectionsPerAddress = 2)))

        repeat(2) { VotifierTester.sendV2(receiver.address, token, "Alex$it", service = "TopG").getOrThrow() }
        val third = VotifierTester.sendV2(receiver.address, token, "Alex2", service = "TopG")

        assertInstanceOf(SculkFailure::class.java, third)
        val rejection = nextRejection()
        assertEquals(Reason.RATE_LIMITED, rejection.reason)
        assertNull(rejection.protocol)
        assertEquals(setOf("Alex0", "Alex1"), setOf(nextVote().username, nextVote().username))
    }

    @Test
    fun `a connection over the connection cap is refused while another is open`() {
        val receiver = open(settings(limits = VoteReceiverLimits(maxConnections = 1)))

        Raw(receiver.address).use { holding ->
            holding.greeting()
            VotifierTester.sendV2(receiver.address, token, "Alex", service = "TopG")
            assertEquals(Reason.CONNECTION_CAP, nextRejection().reason)
        }
        assertTrue(votes.isEmpty())
    }

    @Test
    fun `a slow listener for refused connections does not hold up accepting the next vote`() {
        val release = CountDownLatch(1)
        val receiver = open(settings(limits = VoteReceiverLimits(maxConnections = 1)))
        receiver.rejections.listen { if (it.reason == Reason.CONNECTION_CAP) release.await(10, TimeUnit.SECONDS) }
        try {
            Raw(receiver.address).use { holding ->
                holding.greeting()
                VotifierTester.sendV2(receiver.address, token, "Alex", service = "TopG")
                assertEquals(Reason.CONNECTION_CAP, nextRejection().reason)
            }
            eventually { receiver.health().openConnections == 0 }

            VotifierTester.sendV2(receiver.address, token, "Steve", service = "TopG").getOrThrow()

            assertEquals("Steve", nextVote().username)
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a flood from one address is reported once per window and counted in full`() {
        val receiver = open(settings(limits = VoteReceiverLimits(connectionsPerAddress = 1)))
        VotifierTester.sendV2(receiver.address, token, "Alex", service = "TopG").getOrThrow()

        repeat(5) { VotifierTester.sendV2(receiver.address, token, "Flood$it", service = "TopG") }

        eventually { receiver.health().rejectedBy[Reason.RATE_LIMITED] == 5L }
        assertEquals(Reason.RATE_LIMITED, nextRejection().reason)
        assertNull(rejections.poll(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun `a vote in a protocol the settings switched off is refused`() {
        val receiver = open(settings(acceptV1 = false))

        VotifierTester.sendV1(receiver.address, KEYS.publicKey, "Steve").getOrThrow()

        val rejection = nextRejection()
        assertEquals(Reason.PROTOCOL_DISABLED, rejection.reason)
        assertEquals(VotifierProtocol.V1, rejection.protocol)
    }

    @Test
    fun `closing the scope stops the accept loop and releases the port`() {
        val receiver = open() as EmbeddedVoteReceiver
        val port = receiver.address.port
        Raw(receiver.address).use { stalled ->
            stalled.greeting()

            scope.close()

            assertFalse(receiver.health().listening)
            ServerSocket().use { it.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), port)) }
            val deadline = System.nanoTime() + 2.seconds.inWholeNanoseconds
            while (receiver.accepting && System.nanoTime() < deadline) Thread.onSpinWait()
            assertFalse(receiver.accepting)
            assertEquals(-1, runCatching { stalled.socket.getInputStream().read() }.getOrDefault(-1))
        }
    }

    @Test
    fun `a port already in use is a failure rather than an exception`() {
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { taken ->
            val result =
                VoteReceiver.open(scope, VoteReceiverSettings(port = taken.localPort, host = "127.0.0.1", keys = KEYS, acceptV2 = false))

            val failure = assertInstanceOf(SculkFailure.OperationFailed::class.java, result)
            assertTrue(failure.describe().contains("${taken.localPort}"))
        }
    }

    @Test
    fun `settings with a protocol on but no key or token for it are a failure`() {
        val noKeys = VoteReceiver.open(scope, VoteReceiverSettings(port = 0, tokens = mapOf("default" to token)))
        val noTokens = VoteReceiver.open(scope, VoteReceiverSettings(port = 0, keys = KEYS))

        assertInstanceOf(SculkFailure.InvalidInput::class.java, noKeys)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, noTokens)
    }

    @Test
    fun `opening in a closed scope throws`() {
        val closed = scope.child("closed").also { it.close() }

        val thrown = runCatching { VoteReceiver.open(closed, settings()) }.exceptionOrNull()

        assertInstanceOf(IllegalStateException::class.java, thrown)
    }

    @Test
    fun `health counts accepted and rejected votes by reason and keeps the last error`() {
        val receiver = open()

        VotifierTester.sendV2(receiver.address, token, "Alex", service = "TopG").getOrThrow()
        VotifierTester.sendV2(receiver.address, Secret("wrong"), "Alex", service = "TopG")
        nextVote()
        nextRejection()
        val health = receiver.health()

        assertTrue(health.listening)
        assertEquals(1, health.accepted)
        assertEquals(1, health.rejected)
        assertEquals(mapOf(Reason.BAD_SIGNATURE to 1L), health.rejectedBy)
        assertTrue(health.lastError.orEmpty().startsWith("BAD_SIGNATURE from 127.0.0.1"), health.lastError)
        assertNotNull(health.lastErrorAt)
        assertTrue(health.describe().contains("1 accepted, 1 rejected"), health.describe())
    }

    @Test
    fun `no token or key appears in a rejection, the health or the settings`() {
        val receiver = open()
        VotifierTester.sendV2(receiver.address, Secret("wrong"), "Alex", service = "TopG")
        val rejection = nextRejection()

        val shown = listOf(rejection.toString(), receiver.health().describe(), settings().toString(), KEYS.toString())

        shown.forEach { text ->
            assertFalse(text.contains(token.reveal()), text)
            assertFalse(text.contains(KEYS.publicKeyText.takeLast(40)), text)
        }
    }

    @Test
    fun `an observer starts in the receiver's scope after every listener has run`() {
        val receiver = open()
        val order = CopyOnWriteArrayList<String>()
        receiver.observe { order += "observer ${it.username}" }
        receiver.listen { order += "listener ${it.username}" }

        VotifierTester.sendV2(receiver.address, token, "Alex", service = "TopG").getOrThrow()
        nextVote()
        executor.tickUntil { order.size == 2 }

        assertEquals(listOf("listener Alex", "observer Alex"), order)
    }

    @Test
    fun `a throwing listener is reported and neither stops the others nor the receiver`() {
        val receiver = open()
        receiver.listen { throw IllegalStateException("broken reward") }

        VotifierTester.sendV2(receiver.address, token, "Alex", service = "TopG").getOrThrow()
        VotifierTester.sendV2(receiver.address, token, "Steve", service = "TopG").getOrThrow()

        assertEquals(listOf("Alex", "Steve"), listOf(nextVote().username, nextVote().username))
        eventually { failures.size == 2 }
        val reported = failures.filterIsInstance<SculkFailureException>().map { it.failure }
        assertEquals(2, reported.size)
        assertTrue(reported.all { it is SculkFailure.OperationFailed && it.cause.message == "broken reward" })
    }

    /** A client that misbehaves on purpose. */
    private class Raw(address: InetSocketAddress) : AutoCloseable {
        val socket = Socket().apply {
            connect(address, 5_000)
            soTimeout = 5_000
        }
        private val input: InputStream = socket.getInputStream()

        fun greeting(): String = line().also { check(it.startsWith("VOTIFIER 2 ")) { "greeting was '$it'" } }

        fun send(bytes: ByteArray) {
            socket.getOutputStream().apply {
                write(bytes)
                flush()
            }
        }

        fun line(): String {
            val out = ByteArrayOutputStream()
            while (true) {
                val next = input.read()
                if (next < 0 || next == '\n'.code) break
                out.write(next)
            }
            return out.toString(StandardCharsets.UTF_8).trimEnd('\r')
        }

        override fun close() = socket.close()
    }

    private companion object {
        val KEYS: VotifierKeys = VotifierKeys.generate()
        val OTHER_KEYS: VotifierKeys = VotifierKeys.generate()
    }
}
