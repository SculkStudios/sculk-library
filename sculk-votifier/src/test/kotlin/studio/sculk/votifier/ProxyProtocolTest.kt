package studio.sculk.votifier

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import studio.sculk.votifier.VoteRejection.Reason
import studio.sculk.votifier.testing.VotifierTester
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ProxyProtocolTest {
    private val scope = SculkScope.root("plugin", FakeExecutor()) { throw it }
    private val token = Secret("s3cr3t-token-for-tests")
    private val votes = LinkedBlockingQueue<Vote>()
    private val rejections = LinkedBlockingQueue<VoteRejection>()

    @AfterEach
    fun closeScope() {
        scope.close()
    }

    private fun open(
        proxies: Set<String> = setOf("127.0.0.0/8"),
        perAddress: Int = 120,
        readTimeout: Duration = 5.seconds,
        keys: VotifierKeys? = null,
    ): VoteReceiver {
        val settings = VoteReceiverSettings(
            port = 0,
            host = "127.0.0.1",
            keys = keys,
            tokens = mapOf("default" to token),
            acceptV1 = keys != null,
            limits = VoteReceiverLimits(connectionsPerAddress = perAddress, readTimeout = readTimeout),
            proxies = proxies,
        )
        return VoteReceiver.open(scope, settings, uniqueIds = { null }).getOrThrow().also { receiver ->
            receiver.listen { votes += it }
            receiver.rejections.listen { rejections += it }
        }
    }

    /** Sends [header] and then, once greeted, a v2 vote; the receiver's answer, or null when it closed without one. */
    private fun vote(receiver: VoteReceiver, header: ByteArray): String? = Socket().use { socket ->
        socket.connect(receiver.address, 5_000)
        socket.soTimeout = 5_000
        val output = socket.getOutputStream()
        output.write(header)
        output.flush()
        val input = socket.getInputStream().bufferedReader()
        runCatching {
            val challenge = input.readLine()?.split(' ')?.get(2) ?: return null
            output.write(VotifierWire.encodeV2(challenge, token, "TopG", "Steve", "192.0.2.1", "1765713600"))
            output.flush()
            input.readLine()
        }.getOrNull()
    }

    private fun nextRejection(): VoteRejection = checkNotNull(rejections.poll(5, TimeUnit.SECONDS)) { "no rejection arrived" }

    private fun text(line: String) = "$line\r\n".toByteArray(StandardCharsets.US_ASCII)

    private fun binary(command: Int, family: Int, body: ByteArray, length: Int = body.size): ByteArray =
        SIGNATURE + byteArrayOf((0x20 or command).toByte(), family.toByte(), (length shr 8).toByte(), length.toByte()) + body

    private fun tcp4(from: String) = InetAddress.getByName(from).address + InetAddress.getByName("198.51.100.1").address + PORTS

    private fun tcp6(from: String) = InetAddress.getByName(from).address + InetAddress.getByName("2001:db8::1").address + PORTS

    @Test
    fun `a vote through a trusted proxy is taken after a header of either version`() {
        val receiver = open()
        val headers = listOf(
            text("PROXY TCP4 203.0.113.9 198.51.100.1 51000 8192"),
            text("PROXY TCP6 2001:db8::9 2001:db8::1 51000 8192"),
            text("PROXY UNKNOWN"),
            text("PROXY UNKNOWN ffff:f... whatever the proxy adds"),
            binary(1, 0x11, tcp4("203.0.113.9")),
            binary(1, 0x21, tcp6("2001:db8::9")),
            // A proxy may add its own fields behind the addresses.
            binary(1, 0x11, tcp4("203.0.113.9") + ByteArray(300) { 7 }),
            binary(1, 0x00, ByteArray(0)),
            binary(0, 0x00, ByteArray(0)),
            // What a proxy says about its own connection beyond that is not read.
            binary(0, 0x99, ByteArray(6)),
        )
        headers.forEach { assertEquals("""{"status":"ok"}""", vote(receiver, it)) }
        repeat(headers.size) { assertEquals("Steve", checkNotNull(votes.poll(5, TimeUnit.SECONDS)).username) }
        assertTrue(rejections.isEmpty())
    }

    @Test
    fun `the limit counts the address the header names, so one noisy list does not shut out the others`() {
        val receiver = open(perAddress = 1)
        val noisy = text("PROXY TCP4 203.0.113.9 198.51.100.1 51000 8192")
        assertEquals("""{"status":"ok"}""", vote(receiver, noisy))
        assertNull(vote(receiver, noisy))
        val rejection = nextRejection()
        assertEquals(Reason.RATE_LIMITED, rejection.reason)
        assertEquals("203.0.113.9", rejection.remoteAddress.hostAddress)
        assertEquals("""{"status":"ok"}""", vote(receiver, binary(1, 0x11, tcp4("203.0.113.10"))))
        assertEquals(1, receiver.health().rejected)
    }

    @Test
    fun `a rejected vote is reported under the address the header names`() {
        val receiver = open()
        Socket().use { socket ->
            socket.connect(receiver.address, 5_000)
            socket.getOutputStream().write(text("PROXY TCP4 203.0.113.9 198.51.100.1 51000 8192") + byteArrayOf(0x73, 0x3A, 0, 0))
            socket.shutdownOutput()
            val rejection = nextRejection()
            assertEquals(Reason.MALFORMED, rejection.reason)
            assertEquals("203.0.113.9", rejection.remoteAddress.hostAddress)
        }
    }

    @Test
    fun `a trusted proxy that sends no valid header is turned away`() {
        val receiver = open(readTimeout = 400.milliseconds)
        val wrong = listOf(
            text("PROXY TCP4 203.0.113.9 198.51.100.1 51000"),
            text("PROXY TCP4 2001:db8::9 2001:db8::1 51000 8192"),
            text("PROXY TCP6 203.0.113.9 198.51.100.1 51000 8192"),
            text("PROXY TCP4 list.example 198.51.100.1 51000 8192"),
            text("PROXY TCP4 203.0.113.9 198.51.100.1 51000 99999"),
            text("PROXY TCP4 203.0.113.9 198.51.100.1 51000 8192" + " ".repeat(80)),
            "PROXY TCP4 203.0.113.9 198.51.100.1 51000 8192\n".toByteArray(),
            text("GET / HTTP/1.1"),
            binary(1, 0x11, ByteArray(6)),
            binary(2, 0x11, tcp4("203.0.113.9")),
            binary(1, 0x99, tcp4("203.0.113.9")),
            binary(1, 0x13, tcp4("203.0.113.9")),
            binary(1, 0x11, ByteArray(0), length = 5_000),
            // Nothing at all: the list waits for a greeting and the proxy sends no header of its own.
            ByteArray(0),
        )
        wrong.forEach {
            assertNull(vote(receiver, it))
            val rejection = nextRejection()
            assertEquals(Reason.BAD_PROXY_HEADER, rejection.reason)
            assertEquals("127.0.0.1", rejection.remoteAddress.hostAddress)
        }
        assertTrue(votes.isEmpty())
    }

    @Test
    fun `bad headers count against the limit of the proxy's own address and then are reported once`() {
        val receiver = open(perAddress = 3)
        repeat(20) { assertNull(vote(receiver, text("GET / HTTP/1.1"))) }
        val reasons = List(4) { nextRejection().reason }.groupingBy { it }.eachCount()
        assertEquals(mapOf(Reason.BAD_PROXY_HEADER to 3, Reason.RATE_LIMITED to 1), reasons)
        assertNull(rejections.poll(300, TimeUnit.MILLISECONDS))
        assertEquals(20, receiver.health().rejected)
    }

    @Test
    fun `a proxy that only checks the port is not reported`() {
        val receiver = open()
        Socket().use { it.connect(receiver.address, 5_000) }
        assertNull(rejections.poll(300, TimeUnit.MILLISECONDS))
        assertEquals(0, receiver.health().rejected)
    }

    @Test
    fun `a header from an address that is not trusted is never believed`() {
        val headers = listOf(text("PROXY TCP4 198.51.100.9 198.51.100.1 51000 8192"), binary(1, 0x11, tcp4("198.51.100.9")))
        for (keys in listOf(null, VotifierKeys.generate())) {
            val receiver = open(proxies = setOf("203.0.113.0/24"), keys = keys)
            // With nothing behind it, which is fewer bytes than a v1 vote has, and the connection left open.
            for (header in headers) {
                Socket().use { socket ->
                    socket.connect(receiver.address, 5_000)
                    socket.getOutputStream().write(header)
                    val rejection = checkNotNull(rejections.poll(2, TimeUnit.SECONDS)) { "no rejection before the read timeout" }
                    assertEquals(Reason.BAD_PROXY_HEADER, rejection.reason)
                    assertEquals("127.0.0.1", rejection.remoteAddress.hostAddress)
                }
            }
            assertEquals(SculkResult.ok(), VotifierTester.sendV2(receiver.address, token, "Alex"))
            assertEquals("Alex", checkNotNull(votes.poll(5, TimeUnit.SECONDS)).username)
        }
    }

    @Test
    fun `a header is read no further than its own end`() {
        listOf(text("PROXY TCP4 203.0.113.9 198.51.100.1 51000 8192"), binary(1, 0x21, tcp6("2001:db8::9"))).forEach { header ->
            val input = ByteArrayInputStream(header + "vote".toByteArray())
            val read = ProxyProtocol.read { buffer, offset, length -> maxOf(0, input.readNBytes(buffer, offset, length)) }
            assertInstanceOf(ProxyProtocol.Header.From::class.java, read)
            assertEquals("vote", input.readAllBytes().decodeToString())
        }
    }

    @Test
    fun `a range holds its own addresses only`() {
        val trusted =
            TrustedProxies.of(listOf("203.0.113.7", "198.51.100.128/25", "10.0.0.0/7", "2001:db8::/33", " 192.0.2.1 ")).getOrThrow()
        fun holds(address: String) = InetAddress.getByName(address) in trusted
        listOf("203.0.113.7", "198.51.100.128", "198.51.100.255", "11.255.0.1", "2001:db8:7fff::1", "192.0.2.1").forEach {
            assertTrue(holds(it), it)
        }
        listOf("203.0.113.8", "198.51.100.127", "12.0.0.1", "2001:db8:8000::1", "2001:db9::1", "::1").forEach { assertTrue(!holds(it), it) }
    }

    @Test
    fun `a proxy that is not an address, or a range of every address, fails to open`() {
        val names = listOf("proxy.example.org", "dead.beef", "zz::1", "fe80::1%eth0", "")
        val numbers = listOf("1.2.3", "1.2.3.256", "1.2.3.4/33", "1.2.3.4/x", "1.2.3.4/", "0.0.0.0/0", "::/0")
        (names + numbers).forEach { written ->
            val settings = VoteReceiverSettings(port = 0, tokens = mapOf("default" to token), acceptV1 = false, proxies = setOf(written))
            val failure = assertInstanceOf(SculkFailure.InvalidInput::class.java, VoteReceiver.open(scope, settings), written)
            assertEquals("vote receiver proxies", failure.location)
        }
    }

    private companion object {
        val SIGNATURE = byteArrayOf(0x0D, 0x0A, 0x0D, 0x0A, 0x00, 0x0D, 0x0A, 0x51, 0x55, 0x49, 0x54, 0x0A)
        val PORTS = byteArrayOf(0x11, 0x22, 0x20, 0x00)
    }
}
