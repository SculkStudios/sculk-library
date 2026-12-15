package studio.sculk.web

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import studio.sculk.testkit.FakeWebEngine
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class WebServerTest {
    private val failures = CopyOnWriteArrayList<Throwable>()
    private val scope = SculkScope.root("plugin", FakeExecutor()) { failures += it }
    private val engine = FakeWebEngine()

    private suspend fun start(settings: WebSettings = WebSettings(port = 0), block: Routes.Builder.() -> Unit): WebServer =
        WebServer.open(scope, settings, Routes.build(block), engine).getOrThrow()

    private fun safe(path: String): SafePath = checkNotNull(SafePath.parseOrNull(path)) { "$path is not a safe path" }

    @Test
    fun `typed parameters reach the handler and a segment they cannot parse is not found`() = runTest {
        val id = PathParam.int("id")
        val player = PathParam.uuid("player")
        start {
            get("/items/{id}", id) { request -> WebResponse.text("item ${request.param(id) + 1}") }
            get("/players/{player}/name", player) { request -> WebResponse.text(request.param(player).toString()) }
        }
        assertEquals("item 42", engine.get("/items/41").text())
        assertEquals(404, engine.get("/items/forty").status)
        val uuid = UUID.randomUUID()
        assertEquals(uuid.toString(), engine.get("/players/$uuid/name").text())
        assertEquals(404, engine.get("/players/$uuid").status)
    }

    @Test
    fun `a literal segment wins over a parameter whatever the registration order`() = runTest {
        val name = PathParam.string("name")
        start {
            get("/packs/{name}", name) { request -> WebResponse.text("pack ${request.param(name)}") }
            get("/packs/latest") { WebResponse.text("latest") }
        }
        assertEquals("latest", engine.get("/packs/latest").text())
        assertEquals("pack summer", engine.get("/packs/summer").text())
    }

    @Test
    fun `segments and query values are percent-decoded once`() = runTest {
        val name = PathParam.string("name")
        start { get("/echo/{name}", name) { request -> WebResponse.text("${request.param(name)}|${request.query("q")}") } }
        assertEquals("a b%41|x y", engine.get("/echo/a%20b%2541?q=x+y").text())
    }

    @Test
    fun `a string parameter never matches a dot segment or a decoded slash or backslash`() = runTest {
        val name = PathParam.string("name")
        start { get("/echo/{name}", name) { request -> WebResponse.text(request.param(name)) } }
        for (attempt in listOf("/echo/..", "/echo/.", "/echo/%2e%2e", "/echo/a%2Fb", "/echo/..%2Fsecret", "/echo/a%5Cb")) {
            assertEquals(404, engine.get(attempt).status, attempt)
        }
        assertEquals("a.b", engine.get("/echo/a.b").text())
    }

    @Test
    fun `a known path with another method is 405 and lists the allowed methods`() = runTest {
        start {
            get("/thing") { WebResponse.text("got") }
            delete("/thing") { WebResponse.status(204) }
        }
        val response = engine.call("POST", "/thing")
        assertEquals(405, response.status)
        assertEquals("DELETE, GET, HEAD", response.header("Allow"))
        assertEquals(204, engine.call("DELETE", "/thing").status)
    }

    @Test
    fun `HEAD answers a GET route with its headers and no body`() = runTest {
        start { get("/file") { WebResponse.bytes(ByteArray(10), "application/zip") } }
        val response = engine.call("HEAD", "/file")
        assertEquals(200, response.status)
        assertEquals("application/zip", response.header("Content-Type"))
        assertEquals(0, response.body().size)
    }

    @Test
    fun `an unknown method is 501 and a malformed target is 400`() = runTest {
        start { get("/x") { WebResponse.text("x") } }
        assertEquals(501, engine.call("BREW", "/x").status)
        assertEquals(400, engine.get("/x%zz").status)
        assertEquals(400, engine.get("/x%").status)
        assertEquals(400, engine.get("/x%00").status)
        assertEquals(400, engine.get("/x%C3%28").status)
    }

    @Test
    fun `a bearer route refuses a missing or wrong token before the handler runs`() = runTest {
        var ran = 0
        start {
            get("/admin", auth = WebAuth.bearer(Secret("correct-horse-battery-staple-1234"))) {
                ran++
                WebResponse.text("ok")
            }
        }
        val missing = engine.get("/admin")
        assertEquals(401, missing.status)
        assertEquals("Bearer", missing.header("WWW-Authenticate"))
        assertEquals(401, engine.get("/admin", listOf("Authorization" to "Bearer correct-horse-battery-staple-123Y")).status)
        assertEquals(401, engine.get("/admin", listOf("Authorization" to "Basic correct-horse-battery-staple-1234")).status)
        assertEquals(0, ran)
        assertEquals(200, engine.get("/admin", listOf("Authorization" to "bearer correct-horse-battery-staple-1234")).status)
        assertEquals(1, ran)
    }

    @Test
    fun `a shared-secret route compares the header exactly`() = runTest {
        start {
            get("/hook", auth = WebAuth.sharedSecret("X-Token", Secret("a-shared-secret-of-32-bytes-or-so"))) { WebResponse.text("ok") }
        }
        assertEquals(401, engine.get("/hook", listOf("X-Token" to "a-shared-secre")).status)
        assertEquals(200, engine.get("/hook", listOf("x-token" to "a-shared-secret-of-32-bytes-or-so")).status)
    }

    @Test
    fun `a signed webhook runs only when the signature covers the exact body`() = runTest {
        val secret = Secret("webhook-signing-secret-of-32-bytes")
        val received = CopyOnWriteArrayList<String>()
        start {
            post("/hooks/store", auth = WebAuth.hmacSha256("X-Hub-Signature-256", secret)) { request ->
                received += request.bodyText()
                WebResponse.status(204)
            }
        }
        val body = """{"order":7}"""
        val signature = "sha256=" + WebAuth.signHmacSha256(secret, body.toByteArray())
        assertEquals(204, engine.post("/hooks/store", body, listOf("X-Hub-Signature-256" to signature)).status)
        assertEquals(401, engine.post("/hooks/store", """{"order":8}""", listOf("X-Hub-Signature-256" to signature)).status)
        assertEquals(401, engine.post("/hooks/store", body, listOf("X-Hub-Signature-256" to signature.uppercase())).status)
        assertEquals(
            204,
            engine.post(
                "/hooks/store",
                body,
                listOf("X-Hub-Signature-256" to "sha256=" + signature.substringAfter('=').uppercase()),
            ).status,
        )
        assertEquals(401, engine.post("/hooks/store", body).status)
        assertEquals(listOf(body, body), received)
    }

    @Test
    fun `a body above the limit is refused with 413 and the route can raise its own limit`() = runTest {
        var ran = 0
        start(WebSettings(port = 0, limits = WebLimits(maxBodyBytes = 8))) {
            post("/small") {
                ran++
                WebResponse.status(204)
            }
            post("/large", maxBodyBytes = 64) {
                ran++
                WebResponse.status(204)
            }
        }
        assertEquals(413, engine.post("/small", "123456789").status)
        assertEquals(204, engine.post("/small", "12345678").status)
        assertEquals(204, engine.post("/large", "123456789").status)
        assertEquals(2, ran)
    }

    @Test
    fun `a request over the concurrency cap is answered 503 with Retry-After and runs nothing`() = runTest {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var ran = 0
        start(WebSettings(port = 0, limits = WebLimits(maxConcurrentRequests = 1))) {
            get("/held") {
                ran++
                started.complete(Unit)
                release.await()
                WebResponse.text("done")
            }
        }
        val first = async { engine.get("/held") }
        withContext(Dispatchers.IO) { withTimeout(5.seconds) { started.await() } }
        val refused = engine.get("/held")
        assertEquals(503, refused.status)
        assertEquals("1", refused.header("Retry-After"))
        release.complete(Unit)
        assertEquals(200, first.await().status)
        assertEquals(200, engine.get("/held").status)
        assertEquals(2, ran)
    }

    @Test
    fun `a handler past the request timeout is cancelled and answered 503`() = runTest {
        start(WebSettings(port = 0, limits = WebLimits(requestTimeout = 100.milliseconds))) {
            get("/slow") {
                delay(10.seconds)
                WebResponse.text("late")
            }
        }
        assertEquals(503, engine.get("/slow").status)
    }

    @Test
    fun `a response a handler answers after its timeout still runs its whenSent action`() = runTest {
        val sent = AtomicInteger()
        start(WebSettings(port = 0, limits = WebLimits(requestTimeout = 100.milliseconds))) {
            get("/held") {
                try {
                    awaitCancellation()
                } catch (_: CancellationException) {
                    WebResponse.text("late").whenSent { sent.incrementAndGet() }
                }
            }
        }
        assertEquals(503, engine.get("/held").status)
        assertEquals(1, sent.get())
    }

    @Test
    fun `a failing release action cannot replace a timeout`() = runTest {
        start(WebSettings(port = 0, limits = WebLimits(requestTimeout = 100.milliseconds))) {
            get("/held") {
                try {
                    awaitCancellation()
                } catch (_: CancellationException) {
                    WebResponse.text("late").whenSent { error("release after timeout") }
                }
            }
        }
        assertEquals(503, engine.get("/held").status)
        assertEquals("release after timeout", failures.single().cause?.message)
    }

    @Test
    fun `a failing release action cannot mask caller cancellation`() = runTest {
        val entered = CompletableDeferred<Unit>()
        start {
            get("/cancel") {
                entered.complete(Unit)
                try {
                    awaitCancellation()
                } catch (_: CancellationException) {
                    WebResponse.text("late").whenSent { error("release after cancellation") }
                }
            }
        }
        val request = async { engine.get("/cancel") }
        entered.await()
        request.cancelAndJoin()
        assertTrue(request.isCancelled)
        assertEquals("release after cancellation", failures.single().cause?.message)
    }

    @Test
    fun `a handler that throws answers 500 without detail and reports the error to the scope`() = runTest {
        start { get("/boom") { error("secret internals at line 42") } }
        val response = engine.get("/boom")
        assertEquals(500, response.status)
        assertEquals("Internal Server Error", response.text())
        assertEquals(1, failures.size)
        assertTrue(generateSequence(failures.single()) { it.cause }.any { it.message == "secret internals at line 42" })
    }

    @Test
    fun `every response carries nosniff and errors are not cached`() = runTest {
        start { get("/ok") { WebResponse.text("ok") } }
        assertEquals("nosniff", engine.get("/ok").header("X-Content-Type-Options"))
        val missing = engine.get("/missing")
        assertEquals("nosniff", missing.header("X-Content-Type-Options"))
        assertEquals("no-store", missing.header("Cache-Control"))
    }

    @Test
    fun `health reports each check and is 503 when any is down, with no failure detail`() = runTest {
        val server = start {}
        assertEquals("""{"status":"up","checks":{}}""", engine.get("/health").text())
        server.addHealthCheck("database") { SculkResult.ok() }
        val cache = server.addHealthCheck("cache") {
            SculkFailure.OperationFailed("reach valkey", IllegalStateException("password=hunter2"))
        }
        val down = engine.get("/health")
        assertEquals(503, down.status)
        assertEquals("""{"status":"down","checks":{"cache":"down","database":"up"}}""", down.text())
        assertThrows<IllegalStateException> { server.addHealthCheck("database") { SculkResult.ok() } }
        cache.close()
        assertEquals(200, engine.get("/health").status)
    }

    @Test
    fun `a burst of health requests shares its check runs`() = runTest {
        val server = start {}
        val runs = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        server.addHealthCheck("database") {
            runs.incrementAndGet()
            gate.await()
            SculkResult.ok()
        }
        val answers = List(50) { async(start = CoroutineStart.UNDISPATCHED) { engine.get("/health").status } }
        gate.complete(Unit)

        assertEquals(List(50) { 200 }, answers.awaitAll())
        assertEquals(1, runs.get())
    }

    @Test
    fun `cancelling the first health request leaves the current check running for its other callers`() = runTest {
        val server = start {}
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val runs = AtomicInteger()
        val earlier = AtomicInteger()
        server.addHealthCheck("cache") {
            earlier.incrementAndGet()
            SculkResult.ok()
        }
        server.addHealthCheck("database") {
            runs.incrementAndGet()
            entered.complete(Unit)
            release.await()
            SculkResult.ok()
        }
        val starter = async { engine.get("/health") }
        entered.await()
        val waiter = async(start = CoroutineStart.UNDISPATCHED) { engine.get("/health") }
        starter.cancelAndJoin()
        release.complete(Unit)
        assertEquals(200, waiter.await().status)
        assertEquals(1, runs.get())
        assertEquals(1, earlier.get())
    }

    @Test
    fun `a cancelled dependency makes its health check down without cancelling the probe`() = runTest {
        val server = start {}
        val cancelled = CompletableDeferred<Unit>().apply { cancel() }
        server.addHealthCheck("database") {
            cancelled.await()
            SculkResult.ok()
        }
        server.addHealthCheck("storage") { SculkResult.ok() }
        val answer = engine.get("/health")
        assertEquals(503, answer.status)
        assertEquals("""{"status":"down","checks":{"database":"down","storage":"up"}}""", answer.text())
        assertEquals(1, failures.size)
    }

    @Test
    fun `a check ignoring cancellation cannot keep probes waiting or accumulate workers`() = runTest {
        val server = start(WebSettings(port = 0, limits = WebLimits(maxConcurrentRequests = 1))) {}
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val runs = AtomicInteger()
        val registration = server.addHealthCheck("database") {
            runs.incrementAndGet()
            entered.complete(Unit)
            withContext(NonCancellable) { release.await() }
            SculkResult.ok()
        }
        val first = async { engine.get("/health") }
        try {
            entered.await()
            withContext(Dispatchers.Default) {
                withTimeout(10.seconds) {
                    val overflow = engine.get("/health")
                    assertEquals(503, overflow.status)
                    assertEquals("1", overflow.header("Retry-After"))
                    assertEquals(503, first.await().status)
                    assertEquals(503, engine.get("/health").status)
                    assertEquals(1, runs.get())
                    registration.close()
                    assertEquals(200, engine.get("/health").status)
                }
            }
        } finally {
            release.complete(Unit)
            server.close()
        }
    }

    @Test
    fun `stopping a server cancels its outstanding shared health check`() = runTest {
        val server = start {}
        val entered = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        server.addHealthCheck("database") {
            try {
                entered.complete(Unit)
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }
        val request = async { engine.get("/health") }
        entered.await()
        server.close()
        stopped.await()
        request.join()
        assertTrue(request.isCancelled)
    }

    @Test
    fun `health can require auth and can be turned off`() = runTest {
        val token = Secret("metrics-reader-token-of-32-bytes-x")
        start(WebSettings(port = 0, health = WebHealth("/status", WebAuth.bearer(token)))) {}
        assertEquals(404, engine.get("/health").status)
        assertEquals(401, engine.get("/status").status)
        assertEquals(200, engine.get("/status", listOf("Authorization" to "Bearer ${token.reveal()}")).status)
    }

    @Test
    fun `a matching If-None-Match gets 304 with no body`() = runTest {
        val pack = ByteArray(1000) { it.toByte() }
        val etag = ETag.sha1(pack)
        start { get("/pack.zip") { WebResponse.bytes(pack, "application/zip", etag = etag) } }
        val first = engine.get("/pack.zip")
        assertEquals(etag, first.header("ETag"))
        assertEquals(1000, first.body().size)
        val again = engine.get("/pack.zip", listOf("If-None-Match" to "\"other\", $etag"))
        assertEquals(304, again.status)
        assertEquals(0, again.body().size)
        assertEquals(200, engine.get("/pack.zip", listOf("If-None-Match" to "\"other\"")).status)
    }

    @Test
    fun `a rate limit answers 429 with Retry-After and refills with time`() = runTest {
        val clock = FakeClock()
        start(WebSettings(port = 0, clock = clock)) { get("/vote", rateLimit = RequestLimit(2, 1.minutes)) { WebResponse.text("ok") } }
        assertEquals(200, engine.get("/vote").status)
        assertEquals(200, engine.get("/vote").status)
        val limited = engine.get("/vote")
        assertEquals(429, limited.status)
        assertEquals("30", limited.header("Retry-After"))
        assertEquals(200, engine.call("GET", "/vote", remoteAddress = "10.0.0.9").status)
        clock.advance(30.seconds)
        assertEquals(200, engine.get("/vote").status)
    }

    @Test
    fun `IPv6 clients share a bucket per prefix, so rotating addresses in one network gains nothing`() = runTest {
        start(WebSettings(port = 0, clock = FakeClock())) {
            get("/vote", rateLimit = RequestLimit(2, 1.minutes)) { WebResponse.text("ok") }
        }
        val statuses = listOf("2001:db8:1:2::1", "2001:db8:1:2::2", "2001:db8:1:2:ffff:ffff:ffff:ffff").map { address ->
            engine.call("GET", "/vote", remoteAddress = address).status
        }
        assertEquals(listOf(200, 200, 429), statuses)
        assertEquals(200, engine.call("GET", "/vote", remoteAddress = "2001:db8:1:3::1").status, "another /64 is another client")
        assertEquals(200, engine.call("GET", "/vote", remoteAddress = "203.0.113.7").status)
    }

    @Test
    fun `a rate limit buckets by the configured IPv6 prefix and leaves other text as it is`() {
        assertEquals("2001:db8:1:2:0:0:0:0/64", RequestLimit(1, 1.minutes).bucketOf("2001:db8:1:2:abcd::9"))
        assertEquals("2001:db8:0:0:0:0:0:0/48", RequestLimit(1, 1.minutes, ipv6Prefix = 48).bucketOf("2001:db8::1%eth0"))
        assertEquals("1.2.3.4", RequestLimit(1, 1.minutes).bucketOf("::ffff:1.2.3.4"))
        assertEquals("not:an:address:zz", RequestLimit(1, 1.minutes).bucketOf("not:an:address:zz"))
        assertEquals("abc:de:::1", RequestLimit(1, 1.minutes).bucketOf("abc:de:::1"))
        assertThrows<IllegalArgumentException> { RequestLimit(1, 1.minutes, ipv6Prefix = 0) }
    }

    @Test
    fun `forwarded headers are ignored unless the peer is a trusted proxy`() = runTest {
        val clock = FakeClock()
        val seen = CopyOnWriteArrayList<String>()
        val routes: Routes.Builder.() -> Unit = {
            get("/ip") { request ->
                seen += request.clientAddress
                WebResponse.text("ok")
            }
        }
        start(WebSettings(port = 0, clock = clock), routes)
        engine.get("/ip", listOf("X-Forwarded-For" to "6.6.6.6"))
        assertEquals("127.0.0.1", seen.last())

        val proxied = FakeWebEngine()
        WebServer.open(
            scope,
            WebSettings(port = 0, trustedProxies = setOf("127.0.0.1", "10.0.0.2")),
            Routes.build(routes),
            proxied,
        ).getOrThrow()
        proxied.get("/ip", listOf("X-Forwarded-For" to "6.6.6.6, 203.0.113.5, 10.0.0.2"))
        assertEquals("203.0.113.5", seen.last())
        proxied.call("GET", "/ip", listOf("X-Forwarded-For" to "203.0.113.5"), remoteAddress = "198.51.100.1")
        assertEquals("198.51.100.1", seen.last())
    }

    @Test
    fun `a base path is stripped and requests outside it are not found`() = runTest {
        start(WebSettings(port = 0, basePath = "/sculk")) { get("/") { WebResponse.text("root") } }
        assertEquals("root", engine.get("/sculk").text())
        assertEquals("root", engine.get("/sculk/").text())
        assertEquals(404, engine.get("/").status)
        assertEquals(404, engine.get("/sculkx").status)
        assertEquals(200, engine.get("/sculk/health").status)
    }

    @Test
    fun `file serving never leaves its root, never lists a directory and never serves dotfiles`(@TempDir dir: Path) = runTest {
        val root = Files.createDirectories(dir.resolve("public"))
        Files.writeString(root.resolve("pack.zip"), "zip bytes")
        Files.createDirectories(root.resolve("sub")).resolve("a.txt").let { Files.writeString(it, "nested") }
        Files.writeString(root.resolve(".env"), "TOKEN=1")
        Files.writeString(dir.resolve("secret.txt"), "outside")
        val files = FileRoot.of(root).getOrThrow()
        start { files("/files", files) }

        assertEquals("zip bytes", engine.get("/files/pack.zip").text())
        assertEquals("application/zip", engine.get("/files/pack.zip").header("Content-Type"))
        assertEquals("nested", engine.get("/files/sub/a.txt").text())
        val attempts = listOf(
            "/files/../secret.txt", "/files/..%2Fsecret.txt", "/files/%2e%2e/secret.txt", "/files/%2E%2E%2Fsecret.txt",
            "/files/sub/../../secret.txt", "/files/..%5Csecret.txt", "/files/sub", "/files/sub/", "/files/", "/files",
            "/files/.env", "/files/%2eenv", "/files/pack.zip%00.txt", "/files/C:%5Cwindows", "/files//etc/passwd",
        )
        for (attempt in attempts) {
            val response = engine.get(attempt)
            assertTrue(response.status == 404 || response.status == 400, "$attempt answered ${response.status}")
            assertFalse(response.text().contains("outside") || response.text().contains("TOKEN"), attempt)
        }
    }

    @Test
    fun `a file root refuses a real path whose names differ from the request but for case`(@TempDir dir: Path) {
        val root = dir.toRealPath()
        assertTrue(FileRoot.contains(root, safe("pack.zip"), root.resolve("pack.zip")))
        assertTrue(FileRoot.contains(root, safe("PACK.ZIP"), root.resolve("pack.zip")), "Windows matches names without case")
        assertFalse(FileRoot.contains(root, safe("ENV~1"), root.resolve(".env")), "a short name for a dotfile")
        assertFalse(FileRoot.contains(root, safe("GIT~1/config"), root.resolve(".git/config")), "a short name for a dot directory")
        assertFalse(FileRoot.contains(root, safe("link.txt"), root.resolve("target.txt")), "a link to another name")
        assertFalse(FileRoot.contains(root, safe("a/b"), root.resolve("b")), "fewer segments than asked for")
        assertFalse(FileRoot.contains(root, safe("x"), dir.parent.resolve("x")), "outside the root")
    }

    @Test
    fun `a file root never follows a link to a dotfile inside it`(@TempDir dir: Path) {
        val root = Files.createDirectories(dir.resolve("public")).toRealPath()
        Files.writeString(root.resolve(".env"), "TOKEN=1")
        val link = try {
            Files.createSymbolicLink(root.resolve("env.txt"), root.resolve(".env"))
        } catch (_: Exception) {
            null
        }
        assumeTrue(link != null, "this platform or user cannot create symbolic links")
        assertNull(FileRoot.of(root).getOrThrow().find(safe("env.txt")))
    }

    @Test
    fun `a file root refuses a Windows short name for a dotfile`(@TempDir dir: Path) {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"), "short names exist only on Windows")
        val root = Files.createDirectories(dir.resolve("public")).toRealPath()
        val dotfile = Files.writeString(root.resolve(".env"), "TOKEN=1")
        val short = shortName(dotfile)
        assumeTrue(short != null && short != ".env", "8.3 short names are disabled on this volume")
        val files = FileRoot.of(root).getOrThrow()
        assertTrue(Files.isRegularFile(root.resolve(short)), "the short name $short reaches the dotfile")
        assertNull(files.find(safe(checkNotNull(short))))
    }

    // `dir /x` lists each entry's 8.3 short name before its long name, or nothing where short names are disabled.
    private fun shortName(file: Path): String? = try {
        val process = ProcessBuilder("cmd.exe", "/c", "dir", "/x", "/a", file.parent.toString()).redirectErrorStream(true).start()
        val lines = process.inputStream.bufferedReader().readLines()
        process.waitFor()
        val long = file.fileName.toString()
        lines.map { it.trim().split(Regex("\\s+")) }
            .firstOrNull { it.size >= 2 && it.last() == long }
            ?.let { it[it.size - 2] }
            ?.takeIf { '~' in it }
    } catch (_: Exception) {
        null
    }

    @Test
    fun `a port in use fails with a hint and the server stops with its scope`() = runTest {
        val busy = FakeWebEngine(occupiedPorts = setOf(8080))
        val failure = WebServer.open(scope, WebSettings(port = 8080), Routes.NONE, busy)
        assertInstanceOf(WebFailure.PortInUse::class.java, failure)
        assertTrue((failure as SculkFailure).hint.orEmpty().contains("port"))

        val child = scope.child("feature")
        val server = WebServer.open(child, WebSettings(port = 0), Routes.NONE, engine).getOrThrow()
        assertEquals("http://127.0.0.1:${server.port}", server.url)
        assertTrue(engine.isRunning)
        child.close()
        assertTrue(server.isClosed)
        assertFalse(engine.isRunning)
    }

    @Test
    fun `malformed routes and duplicate shapes are programmer errors`() {
        val id = PathParam.int("id")
        assertThrows<IllegalArgumentException> { Route(HttpMethod.GET, "/a/{id}") { WebResponse.status(200) } }
        assertThrows<IllegalArgumentException> { Route(HttpMethod.GET, "/a", listOf(id)) { WebResponse.status(200) } }
        assertThrows<IllegalArgumentException> { Route(HttpMethod.GET, "/a/{id...}", listOf(id)) { WebResponse.status(200) } }
        assertThrows<IllegalArgumentException> { Route(HttpMethod.GET, "a") { WebResponse.status(200) } }
        assertThrows<IllegalArgumentException> { Route(HttpMethod.HEAD, "/a") { WebResponse.status(200) } }
        assertThrows<IllegalArgumentException> { Route(HttpMethod.GET, "/a b") { WebResponse.status(200) } }
        val other = PathParam.string("other")
        assertThrows<IllegalArgumentException> {
            Routes.build {
                get("/a/{id}", id) { WebResponse.status(200) }
                get("/a/{other}", other) { WebResponse.status(200) }
            }
        }
        assertThrows<IllegalArgumentException> { WebResponse.status(200).withHeader("Content-Length", "5") }
        assertThrows<IllegalArgumentException> { WebResponse.status(200).withHeader("X-A", "b\r\nSet-Cookie: x") }
        assertThrows<IllegalArgumentException> { WebAuth.bearer(Secret("short")) }
        assertThrows<IllegalArgumentException> { WebSettings(port = 70_000) }
    }

    @Test
    fun `a safe path refuses every segment that could escape or alias a file`() {
        assertEquals(listOf("a", "b.zip"), SafePath.parseOrNull("a/b.zip")?.segments)
        val refused = listOf("", "/a", "a//b", "..", "a/../b", ".", ".git/config", "a\\b", "C:", "a:b", "nul\u0000", "a.", "a ", "x?y", "*")
        for (path in refused) assertNull(SafePath.parseOrNull(path), path)
    }

    @Test
    fun `constant-time comparison agrees with equality`() {
        assertTrue(WebAuth.constantTimeEquals("same-value", "same-value"))
        assertFalse(WebAuth.constantTimeEquals("same-value", "same-valuf"))
        assertFalse(WebAuth.constantTimeEquals("short", "a much longer value"))
    }

    @Test
    fun `a shared body is reused by every response built from it and exposed only read-only`() {
        val body = WebBody.Bytes.of(byteArrayOf(1, 2, 3))
        val first = WebResponse.bytes(body, etag = "\"x\"")
        val second = WebResponse.bytes(body).withHeader("Cache-Control", "no-store")
        assertSame(body, first.body)
        assertSame(body, second.body)
        assertTrue(body.buffer().isReadOnly)
        assertEquals(3, body.buffer().remaining())
    }

    @Test
    fun `a response's whenSent action runs once when the engine has sent it, a 304 included`() = runTest {
        val sent = AtomicInteger()
        start {
            get("/pack") { WebResponse.bytes(byteArrayOf(1), etag = "\"v1\"").whenSent { sent.incrementAndGet() } }
        }
        assertEquals(200, engine.get("/pack").status)
        assertEquals(304, engine.get("/pack", listOf("If-None-Match" to "\"v1\"")).status)
        assertEquals(2, sent.get())
        val response = WebResponse.status(204).whenSent { sent.incrementAndGet() }
        response.withHeader("X-A", "b").sent()
        response.sent()
        assertEquals(3, sent.get())
    }
}
