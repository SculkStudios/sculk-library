package studio.sculk.resourcepack

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds

/** ExternalPackHost.fetch against a raw socket that misbehaves on purpose. */
class ExternalFetchTest {
    private val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())

    @AfterEach
    fun close() {
        server.close()
    }

    private fun serve(respond: (Socket) -> Unit) {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: Exception) {
                    return@thread
                }
                thread(isDaemon = true) { socket.use { runCatching { respond(it) } } }
            }
        }
    }

    private val url get() = URI.create("http://127.0.0.1:${server.localPort}/pack.zip")

    @Test
    fun `a server that trickles the body forever is cut off at the deadline`() = runTest {
        serve { socket ->
            val out = socket.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Length: 100000000\r\n\r\n".toByteArray())
            out.flush()
            repeat(600) {
                out.write(0)
                out.flush()
                Thread.sleep(100)
            }
        }
        val started = System.nanoTime()
        val result = ExternalPackHost.fetch(url, operationTimeout = 2.seconds, allowPrivateNetwork = true)
        assertInstanceOf(PackFailure.Unreachable::class.java, result)
        assertTrue(System.nanoTime() - started < 15_000_000_000L, "returned only after the server gave up")
    }

    @Test
    fun `a malformed redirect fails as unreachable instead of throwing`() = runTest {
        serve { socket ->
            socket.getInputStream().read(ByteArray(4096))
            socket.getOutputStream().write("HTTP/1.1 302 Found\r\nLocation: http://[not a host/\r\nContent-Length: 0\r\n\r\n".toByteArray())
        }
        assertInstanceOf(
            PackFailure.Unreachable::class.java,
            ExternalPackHost.fetch(url, operationTimeout = 5.seconds, allowPrivateNetwork = true),
        )
    }

    @Test
    fun `carrier-grade NAT addresses are refused like the other private ranges`() = runTest {
        for (address in listOf("100.64.0.1", "100.100.100.100", "100.127.255.254")) {
            assertInstanceOf(PackFailure.Refused::class.java, ExternalPackHost.fetch(URI.create("https://$address/pack.zip")), address)
        }
    }
}
