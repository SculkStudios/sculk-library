@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package studio.sculk.licensing

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

internal class LicenseTransportTest {
    private class Loopback : AutoCloseable {
        val requests = AtomicInteger()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

        init {
            server.createContext("/") { exchange ->
                exchange.use {
                    requests.incrementAndGet()
                    it.requestBody.readAllBytes()
                    when (it.requestURI.path) {
                        "/redirect" -> {
                            it.responseHeaders.add("Location", "/other")
                            it.sendResponseHeaders(307, -1)
                        }

                        "/busy" -> {
                            it.responseHeaders.add("Retry-After", "30")
                            it.responseHeaders.add("X-Request-Id", "019bb123-abcd-7123-8123-000000000001")
                            it.sendResponseHeaders(503, -1)
                        }

                        "/trickle" -> {
                            it.sendResponseHeaders(200, 0)
                            try {
                                repeat(3) { _ ->
                                    it.responseBody.write(1)
                                    it.responseBody.flush()
                                }
                                started.countDown()
                                release.await(5, TimeUnit.SECONDS)
                            } catch (_: IOException) {
                                // Cancellation may close the connection before the server finishes.
                            }
                        }

                        else -> {
                            it.sendResponseHeaders(200, 0)
                            it.responseBody.write(ByteArray(if (it.requestURI.path == "/limit") 16384 else 16385))
                        }
                    }
                }
            }
            server.start()
        }

        suspend fun post(path: String, client: HttpClient): LicenseResponse =
            JdkTransport.post(URI.create("http://127.0.0.1:${server.address.port}/$path"), byteArrayOf(), client)

        override fun close() {
            release.countDown()
            server.stop(0)
        }
    }

    @Test
    fun `JDK exchange follows no redirect caps chunked bodies and releases every client`() = runTest {
        withContext(Dispatchers.IO) {
            Loopback().use { server ->
                suspend fun send(path: String): LicenseResponse {
                    val client = JdkTransport.client()
                    val result = server.post(path, client)
                    assertTrue(client.awaitTermination(Duration.ofSeconds(5)))
                    return result
                }
                assertEquals(307, send("redirect").status)
                assertEquals(1, server.requests.get())
                val busy = send("busy")
                assertEquals(30.seconds, busy.retryAfter)
                assertEquals("019bb123-abcd-7123-8123-000000000001", busy.requestId)
                assertEquals(16384, send("limit").bytes?.size)
                val over = send("over")
                assertEquals(200, over.status)
                assertEquals(16385, over.bytes?.size)
            }
        }
    }

    @Test
    fun `the outer deadline cancels an incomplete streaming JDK response and shuts down its client`() = runTest {
        Loopback().use { server ->
            val client = JdkTransport.client()
            val result = async { server.post("trickle", client) }
            try {
                runCurrent()
                assertTrue(server.started.await(5, TimeUnit.SECONDS))
                advanceTimeBy(15000)
                runCurrent()
                assertTrue(result.isCompleted)
                assertNull(result.await().status)
            } finally {
                server.release.countDown()
                result.cancel()
            }
            try {
                assertTrue(client.awaitTermination(Duration.ofSeconds(5)))
            } finally {
                client.shutdownNow()
            }
        }
    }
}
