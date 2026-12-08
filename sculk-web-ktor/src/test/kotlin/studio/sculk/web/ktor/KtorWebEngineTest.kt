package studio.sculk.web.ktor

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import studio.sculk.web.ETag
import studio.sculk.web.FileRoot
import studio.sculk.web.PathParam
import studio.sculk.web.Routes
import studio.sculk.web.WebAuth
import studio.sculk.web.WebFailure
import studio.sculk.web.WebLimits
import studio.sculk.web.WebResponse
import studio.sculk.web.WebServer
import studio.sculk.web.WebSettings
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The CIO engine over a real loopback socket, driven by the JDK's HTTP client and by raw request bytes. */
class KtorWebEngineTest {
    private val failures = CopyOnWriteArrayList<Throwable>()
    private val scope = SculkScope.root("plugin", FakeExecutor()) { failures += it }
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    private val secret = Secret("webhook-signing-secret-of-32-bytes")
    private val token = Secret("an-admin-bearer-token-of-32-bytes")

    @AfterEach
    fun close() {
        scope.close()
        client.close()
    }

    private suspend fun start(settings: WebSettings = WebSettings(port = 0), files: FileRoot? = null): WebServer {
        val id = PathParam.int("id")
        val routes = Routes.build {
            get("/items/{id}", id) { request -> WebResponse.text("item ${request.param(id)} ${request.query("view")}") }
            get("/admin", auth = WebAuth.bearer(token)) { WebResponse.text("welcome") }
            post("/hooks/store", auth = WebAuth.hmacSha256("X-Hub-Signature-256", secret)) { request ->
                WebResponse.text("got ${request.bodyText()}")
            }
            post("/upload", maxBodyBytes = 16) { request -> WebResponse.text("${request.bodySize}") }
            get("/pack.zip") { WebResponse.bytes(PACK, "application/zip", etag = ETag.sha1(PACK)) }
            get("/slow") {
                delay(10.seconds)
                WebResponse.text("late")
            }
            get("/boom") { throw IllegalStateException("internal detail that must not leak") }
            if (files != null) files("/files", files)
        }
        return WebServer.start(scope, KtorWebEngine(), settings, routes).getOrThrow()
    }

    private fun get(server: WebServer, path: String, vararg headers: String): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI.create(server.url + path)).timeout(Duration.ofSeconds(10))
        if (headers.isNotEmpty()) builder.headers(*headers)
        return client.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun post(server: WebServer, path: String, body: String, vararg headers: String): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI.create(server.url + path)).timeout(Duration.ofSeconds(10))
        if (headers.isNotEmpty()) builder.headers(*headers)
        return client.send(builder.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString())
    }

    /** Sends [request] byte for byte, as a hostile client would, and returns the status line and the rest. */
    private fun raw(server: WebServer, request: String): Pair<String, String> = Socket(LOOPBACK, server.port).use { socket ->
        socket.soTimeout = 10_000
        socket.getOutputStream().apply {
            write(request.toByteArray(Charsets.ISO_8859_1))
            flush()
        }
        val response = socket.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
        response.substringBefore("\r\n") to response.substringAfter("\r\n")
    }

    @Test
    fun `routes, typed parameters and query values work over a real socket`() = runTest {
        val server = start()
        assertEquals("127.0.0.1", server.host)
        assertTrue(server.port > 0)
        val response = get(server, "/items/7?view=full")
        assertEquals(200, response.statusCode())
        assertEquals("item 7 full", response.body())
        assertEquals("nosniff", response.headers().firstValue("X-Content-Type-Options").orElse(null))
        assertEquals(404, get(server, "/items/seven").statusCode())
        assertEquals(404, get(server, "/nothing").statusCode())
        val wrongMethod = post(server, "/items/7", "")
        assertEquals(405, wrongMethod.statusCode())
        assertEquals("GET, HEAD", wrongMethod.headers().firstValue("Allow").orElse(null))
    }

    @Test
    fun `bearer auth refuses before the handler and accepts the right token`() = runTest {
        val server = start()
        assertEquals(401, get(server, "/admin").statusCode())
        assertEquals(401, get(server, "/admin", "Authorization", "Bearer wrong-token-of-length").statusCode())
        val ok = get(server, "/admin", "Authorization", "Bearer ${token.reveal()}")
        assertEquals(200, ok.statusCode())
        assertEquals("welcome", ok.body())
    }

    @Test
    fun `a webhook is accepted only with a signature over its exact body`() = runTest {
        val server = start()
        val body = """{"order":42}"""
        val signature = "sha256=" + WebAuth.signHmacSha256(secret, body.toByteArray())
        val ok = post(server, "/hooks/store", body, "X-Hub-Signature-256", signature)
        assertEquals(200, ok.statusCode())
        assertEquals("got $body", ok.body())
        assertEquals(401, post(server, "/hooks/store", """{"order":43}""", "X-Hub-Signature-256", signature).statusCode())
        assertEquals(401, post(server, "/hooks/store", body).statusCode())
    }

    @Test
    fun `bodies above the limit are refused whether declared or chunked`() = runTest {
        val server = start()
        assertEquals("16", post(server, "/upload", "x".repeat(16)).body())
        assertEquals(413, post(server, "/upload", "x".repeat(17)).statusCode())
        val chunk = "x".repeat(40)
        val (status, _) = raw(
            server,
            "POST /upload HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n" +
                "${chunk.length.toString(16)}\r\n$chunk\r\n0\r\n\r\n",
        )
        assertTrue(status.contains(" 413 "), status)
    }

    @Test
    fun `a slow handler times out with 503 and a failing one answers 500 without detail`() = runTest {
        val server = start(WebSettings(port = 0, limits = WebLimits(requestTimeout = 200.milliseconds)))
        assertEquals(503, get(server, "/slow").statusCode())
        val boom = get(server, "/boom")
        assertEquals(500, boom.statusCode())
        assertEquals("Internal Server Error", boom.body())
        assertFalse(boom.body().contains("internal detail"))
        assertEquals(1, failures.size)
    }

    @Test
    fun `health, HEAD and conditional GET behave as HTTP clients expect`() = runTest {
        val server = start()
        server.addHealthCheck("database") { SculkResult.ok() }
        val health = get(server, "/health")
        assertEquals(200, health.statusCode())
        assertEquals("""{"status":"up","checks":{"database":"up"}}""", health.body())
        assertEquals("application/json", health.headers().firstValue("Content-Type").orElse(null))

        val head = client.send(
            HttpRequest.newBuilder(URI.create(server.url + "/pack.zip")).method("HEAD", HttpRequest.BodyPublishers.noBody()).build(),
            HttpResponse.BodyHandlers.ofByteArray(),
        )
        assertEquals(200, head.statusCode())
        assertEquals(PACK.size.toString(), head.headers().firstValue("Content-Length").orElse(null))
        assertEquals(0, head.body().size)

        val pack = HttpRequest.newBuilder(URI.create(server.url + "/pack.zip")).build()
        val full = client.send(pack, HttpResponse.BodyHandlers.ofByteArray())
        assertTrue(PACK.contentEquals(full.body()))
        val etag = full.headers().firstValue("ETag").orElseThrow()
        assertEquals(ETag.sha1(PACK), etag)
        assertEquals(304, get(server, "/pack.zip", "If-None-Match", etag).statusCode())
    }

    @Test
    fun `file serving refuses every traversal a raw client can send`(@TempDir dir: Path) = runTest {
        val root = Files.createDirectories(dir.resolve("public"))
        Files.writeString(root.resolve("pack.zip"), "inside")
        Files.createDirectories(root.resolve("sub"))
        Files.writeString(root.resolve(".env"), "TOKEN=1")
        Files.writeString(dir.resolve("secret.txt"), "outside")
        val server = start(files = FileRoot.of(root).getOrThrow())
        assertEquals("inside", get(server, "/files/pack.zip").body())

        val attempts = listOf(
            "/files/../secret.txt", "/files/..%2Fsecret.txt", "/files/%2e%2e/secret.txt", "/files/%2e%2e%2fsecret.txt",
            "/files/sub/../../secret.txt", "/files/..%5Csecret.txt", "/files/..\\secret.txt", "/files/sub", "/files/sub/",
            "/files/.env", "/files/pack.zip%00", "/files//secret.txt", "/files/%252e%252e/secret.txt",
        )
        for (target in attempts) {
            val (status, rest) = raw(server, "GET $target HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
            assertTrue(status.contains(" 404 ") || status.contains(" 400 "), "$target answered $status")
            assertFalse(rest.contains("outside") || rest.contains("TOKEN"), target)
        }
    }

    @Test
    fun `a port in use fails with a hint and a closed server frees its port at once`() = runTest {
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { taken ->
            val failure = WebServer.start(scope, KtorWebEngine(), WebSettings(port = taken.localPort), Routes.NONE)
            assertInstanceOf(WebFailure.PortInUse::class.java, failure)
        }
        val child = scope.child("first")
        val first = WebServer.start(child, KtorWebEngine(), WebSettings(port = 0), Routes.NONE).getOrThrow()
        val port = first.port
        assertEquals(200, get(first, "/health").statusCode())
        child.close()
        assertTrue(first.isClosed)
        val again = WebServer.start(scope, KtorWebEngine(), WebSettings(port = port), Routes.NONE).getOrThrow()
        assertEquals(port, again.port)
    }

    private companion object {
        private val PACK = ByteArray(4096) { (it * 31).toByte() }
        private val LOOPBACK = InetAddress.getLoopbackAddress()
    }
}
