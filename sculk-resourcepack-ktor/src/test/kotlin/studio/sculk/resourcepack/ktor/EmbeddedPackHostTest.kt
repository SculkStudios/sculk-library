package studio.sculk.resourcepack.ktor

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.resourcepack.ExternalPackHost
import studio.sculk.resourcepack.PackFailure
import studio.sculk.resourcepack.Sha1
import studio.sculk.testkit.FakeExecutor
import studio.sculk.testkit.FakeWebEngine
import studio.sculk.web.RequestLimit
import studio.sculk.web.WebSettings
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.minutes

/** The host over a real loopback socket on Ktor CIO, and its routing through the fake engine. */
class EmbeddedPackHostTest {
    private val failures = CopyOnWriteArrayList<Throwable>()
    private val scope = SculkScope.root("plugin", FakeExecutor()) { failures += it }
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    private val pack = ByteArray(4096) { (it * 31).toByte() }

    @AfterEach
    fun close() {
        scope.close()
        client.close()
        assertTrue(failures.isEmpty(), "handler failures: $failures")
    }

    private fun get(url: URI, vararg headers: Pair<String, String>): HttpResponse<ByteArray> {
        val request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(10))
        headers.forEach { (name, value) -> request.header(name, value) }
        return client.send(request.GET().build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    @Test
    fun `aliases share one body until the last name is replaced or unpublished`() = runTest {
        val settings = PackHostSettings(WebSettings(port = 0), maxTotalBytes = pack.size.toLong())
        val host = EmbeddedPackHost.open(scope, settings, FakeWebEngine()).getOrThrow()
        for ((first, last) in listOf("ui" to "copy", "copy" to "ui")) {
            val hash = host.publish("ui", pack).getOrThrow().sha1.hex
            val body = host.download(hash, "client", true, null).body
            host.publish("copy", pack.copyOf()).getOrThrow()
            assertSame(body, host.download(hash, "client", true, null).body)
            assertInstanceOf(SculkFailure.InvalidInput::class.java, host.publish(last, byteArrayOf(1)))
            assertTrue(host.unpublish(first))
            assertSame(body, host.download(hash, "client", true, null).body)
            host.publish(last, byteArrayOf(1)).getOrThrow()
            assertEquals(404, host.download(hash, "client", true, null).status)
            assertTrue(host.unpublish(last))
        }
    }

    @Test
    fun `a published pack is served with its SHA-1 as the entity tag and 304 when the client has it`() = runTest {
        val host = EmbeddedPackHost.open(scope, PackHostSettings(WebSettings(port = 0))).getOrThrow()
        val hosted = host.publish("ui", pack).getOrThrow()
        assertEquals(Sha1.of(pack), hosted.sha1)
        assertTrue(hosted.url.toString().endsWith("/packs/${hosted.sha1}.zip"), hosted.url.toString())
        val first = get(hosted.url)
        assertEquals(200, first.statusCode())
        assertArrayEquals(pack, first.body())
        assertEquals("\"${hosted.sha1}\"", first.headers().firstValue("ETag").orElse(null))
        assertEquals("application/zip", first.headers().firstValue("Content-Type").orElse(null))
        val again = get(hosted.url, "If-None-Match" to "\"${hosted.sha1}\"")
        assertEquals(304, again.statusCode())
        assertEquals(0, again.body().size)
    }

    @Test
    fun `anything but a published pack path is not found, health included`() = runTest {
        val host = EmbeddedPackHost.open(scope, PackHostSettings(WebSettings(port = 0))).getOrThrow()
        val hosted = host.publish("ui", pack).getOrThrow()
        val base = host.publicUrl.toString()
        listOf(
            "/",
            "/health",
            "/packs/",
            "/packs/${"0".repeat(40)}.zip",
            "/packs/${hosted.sha1}",
            "/packs/../pack.zip",
            "/ui.zip",
        ).forEach { path ->
            assertEquals(404, get(URI.create(base + path)).statusCode(), path)
        }
    }

    @Test
    fun `republishing a name serves the new build and drops the old one`() = runTest {
        val host = EmbeddedPackHost.open(scope, PackHostSettings(WebSettings(port = 0))).getOrThrow()
        val old = host.publish("ui", pack).getOrThrow()
        val new = host.publish("ui", pack + byteArrayOf(1)).getOrThrow()
        assertEquals(404, get(old.url).statusCode())
        assertEquals(200, get(new.url).statusCode())
        assertTrue(host.unpublish("ui"))
        assertEquals(404, get(new.url).statusCode())
    }

    @Test
    fun `the public URL names the proxy, not the bound socket`() = runTest {
        val engine = FakeWebEngine()
        val settings =
            PackHostSettings(
                WebSettings(port = 0, basePath = "/mc", trustedProxies = setOf("10.0.0.2")),
                publicUrl = URI.create("https://packs.example.com/mc"),
            )
        val host = EmbeddedPackHost.open(scope, settings, engine).getOrThrow()
        val hosted = host.publish("ui", pack).getOrThrow()
        assertEquals(URI.create("https://packs.example.com/mc/packs/${hosted.sha1}.zip"), hosted.url)
        assertEquals(200, engine.call("GET", "/mc/packs/${hosted.sha1}.zip").status)
        assertEquals(404, engine.call("GET", "/packs/${hosted.sha1}.zip").status)
    }

    @Test
    fun `a client over the rate limit is told to retry later`() = runTest {
        val engine = FakeWebEngine()
        val host = EmbeddedPackHost.open(
            scope,
            PackHostSettings(WebSettings(port = 0, rateLimit = RequestLimit(2, 1.minutes))),
            engine,
        ).getOrThrow()
        val path = "/packs/${host.publish("ui", pack).getOrThrow().sha1}.zip"
        assertEquals(listOf(200, 200, 429), List(3) { engine.call("GET", path).status })
    }

    @Test
    fun `publishing past the memory cap fails and keeps the packs already published, and replacing a pack frees its bytes`() = runTest {
        val host = EmbeddedPackHost.open(
            scope,
            PackHostSettings(WebSettings(port = 0), maxTotalBytes = 2L * pack.size),
            FakeWebEngine(),
        ).getOrThrow()
        host.publish("ui", pack).getOrThrow()
        host.publish("ui-copy", pack).getOrThrow()
        val other = pack + byteArrayOf(1)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, host.publish("sounds", other))
        assertEquals(listOf("ui", "ui-copy"), host.published.map { it.name }.sorted())
        assertTrue(host.unpublish("ui-copy"))
        assertEquals(other.size.toLong(), host.publish("ui", other).getOrThrow().size)
    }

    @Test
    fun `concurrent downloads of a pack share its one stored copy instead of copying it per request`() = runTest {
        val host = EmbeddedPackHost.open(scope, PackHostSettings(WebSettings(port = 0)), FakeWebEngine()).getOrThrow()
        val hex = host.publish("ui", pack).getOrThrow().sha1.hex
        val responses = List(4) { host.download(hex, "10.0.0.$it", head = false, ifNoneMatch = null) }
        responses.forEach { assertSame(responses[0].body, it.body) }
        responses.forEach { it.sent() }
        assertEquals(0, host.downloadsInFlight)
    }

    @Test
    fun `downloads over the per-client or global cap are refused with Retry-After until one is sent`() = runTest {
        val settings = PackHostSettings(WebSettings(port = 0), maxDownloads = 3, maxDownloadsPerClient = 2)
        val host = EmbeddedPackHost.open(scope, settings, FakeWebEngine()).getOrThrow()
        val hex = host.publish("ui", pack).getOrThrow().sha1.hex
        val a1 = host.download(hex, "a", head = false, ifNoneMatch = null)
        host.download(hex, "a", head = false, ifNoneMatch = null)
        val perClient = host.download(hex, "a", head = false, ifNoneMatch = null)
        assertEquals(429, perClient.status)
        assertEquals("5", perClient.headers.first { it.first == "Retry-After" }.second)
        host.download(hex, "b", head = false, ifNoneMatch = null)
        val global = host.download(hex, "c", head = false, ifNoneMatch = null)
        assertEquals(503, global.status)
        assertTrue(global.headers.any { it.first == "Retry-After" })
        a1.sent()
        a1.sent()
        assertEquals(200, host.download(hex, "c", head = false, ifNoneMatch = null).status)
        assertEquals(3, host.downloadsInFlight)
    }

    @Test
    fun `HEAD and a request the client's copy satisfies take no download slot even at the cap`() = runTest {
        val settings = PackHostSettings(WebSettings(port = 0), maxDownloads = 1, maxDownloadsPerClient = 1)
        val host = EmbeddedPackHost.open(scope, settings, FakeWebEngine()).getOrThrow()
        val hex = host.publish("ui", pack).getOrThrow().sha1.hex
        host.download(hex, "a", head = false, ifNoneMatch = null)
        assertEquals(200, host.download(hex, "b", head = true, ifNoneMatch = null).status)
        assertEquals(200, host.download(hex, "b", head = false, ifNoneMatch = "\"$hex\"").status)
        assertEquals(1, host.downloadsInFlight)
    }

    @Test
    fun `the real engine streams a large pack and frees each download slot once it is sent`() = runTest {
        val settings = PackHostSettings(WebSettings(port = 0), maxDownloads = 1, maxDownloadsPerClient = 1)
        val host = EmbeddedPackHost.open(scope, settings).getOrThrow()
        val large = ByteArray(3 * 1024 * 1024 + 7) { (it * 7).toByte() }
        val hosted = host.publish("ui", large).getOrThrow()
        repeat(3) {
            assertArrayEquals(large, get(hosted.url).body())
            awaitNoDownloads(host)
        }
        val head = HttpRequest.newBuilder(hosted.url).method("HEAD", HttpRequest.BodyPublishers.noBody()).build()
        assertEquals(200, client.send(head, HttpResponse.BodyHandlers.discarding()).statusCode())
    }

    // The client can hold the last byte a moment before the server's write returns and frees the slot.
    private fun awaitNoDownloads(host: EmbeddedPackHost) {
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (host.downloadsInFlight > 0 && System.nanoTime() < deadline) Thread.sleep(5)
        assertEquals(0, host.downloadsInFlight)
    }

    @Test
    fun `an external host verifies that its URL serves the same build`() = runTest {
        val embedded = EmbeddedPackHost.open(scope, PackHostSettings(WebSettings(port = 0))).getOrThrow()
        val hosted = embedded.publish("ui", pack).getOrThrow()
        val fetched = ExternalPackHost.fetch(hosted.url, allowPrivateNetwork = true).getOrThrow()
        assertEquals(hosted.sha1, fetched.sha1)
        assertEquals(pack.size.toLong(), fetched.size)
        val external = ExternalPackHost(URI.create("${embedded.publicUrl}/packs"), verify = true, allowPrivateNetwork = true)
        assertInstanceOf(PackFailure.Unreachable::class.java, external.publish("ui", pack), "served by hash, not by name")
    }

    @Test
    fun `fetching refuses plain http and private addresses unless allowed`() = runTest {
        val embedded = EmbeddedPackHost.open(scope, PackHostSettings(WebSettings(port = 0))).getOrThrow()
        val hosted = embedded.publish("ui", pack).getOrThrow()
        assertInstanceOf(PackFailure.Refused::class.java, ExternalPackHost.fetch(hosted.url))
        assertInstanceOf(
            PackFailure.Refused::class.java,
            ExternalPackHost.fetch(URI.create("https://127.0.0.1:${embedded.port}/packs/x.zip")),
        )
        assertInstanceOf(PackFailure.Refused::class.java, ExternalPackHost.fetch(URI.create("https://10.1.2.3/pack.zip")))
        assertInstanceOf(
            PackFailure.Refused::class.java,
            ExternalPackHost(URI.create("${embedded.publicUrl}/packs"), verify = true).publish("ui", pack),
        )
    }
}
