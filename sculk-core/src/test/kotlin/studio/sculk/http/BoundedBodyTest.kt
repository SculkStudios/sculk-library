package studio.sculk.http

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest

class BoundedBodyTest {
    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val client = HttpClient.newHttpClient()

    private fun serve(path: String, body: ByteArray, chunked: Boolean) {
        server.createContext(path) { exchange ->
            exchange.sendResponseHeaders(200, if (chunked) 0 else body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
    }

    private fun get(path: String, limit: Long): ByteArray {
        server.start()
        val uri = URI.create("http://127.0.0.1:${server.address.port}$path")
        return client.send(HttpRequest.newBuilder(uri).build(), BoundedBody.bytes(limit)).body()
    }

    // HttpClient.send wraps the subscriber's failure in a fresh IOException.
    private fun tooLarge(error: Throwable): BodyTooLargeException =
        generateSequence(error) { it.cause }.filterIsInstance<BodyTooLargeException>().firstOrNull() ?: throw AssertionError(error)

    @AfterEach
    fun stop() {
        server.stop(0)
        client.close()
    }

    @Test
    fun `a body within the cap is read whole`() {
        val body = ByteArray(10_000) { it.toByte() }
        serve("/ok", body, chunked = true)
        assertArrayEquals(body, get("/ok", 10_000))
    }

    @Test
    fun `a chunked body past the cap fails rather than being buffered`() {
        serve("/big", ByteArray(100_000), chunked = true)
        val error = assertThrows<IOException> { get("/big", 1_000) }
        assertEquals(1_000, tooLarge(error).limit)
    }

    @Test
    fun `a Content-Length above the cap is refused before the body is read`() {
        serve("/announced", ByteArray(5_000), chunked = false)
        assertEquals(4_999, tooLarge(assertThrows<IOException> { get("/announced", 4_999) }).limit)
    }
}
