package studio.sculk.update

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.failureOrNull
import studio.sculk.getOrThrow
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Checks against a real loopback HTTP server that answers as each service does. */
class UpdateCheckerTest {
    private val requests = CopyOnWriteArrayList<String>()
    private var status = 200
    private var body = ""
    private var stall = 0L
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            requests += exchange.requestURI.toString()
            Thread.sleep(stall)
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong().coerceAtLeast(1))
            exchange.responseBody.use { if (bytes.isNotEmpty()) it.write(bytes) else it.write(' '.code) }
        }
        start()
    }
    private val api = "http://127.0.0.1:${server.address.port}"

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    // runTest's clock is virtual; the requests here take real time, so their timeouts must too.
    private suspend fun UpdateChecker.real() = withContext(Dispatchers.Default) { check() }

    @Test
    fun `Modrinth picks the newest version of an allowed type for the plugin's loader`() = runTest {
        body = """
            [
              {"version_number":"2.1.0-beta.1","version_type":"beta","loaders":["paper"],"date_published":"2026-12-05T00:00:00Z"},
              {"version_number":"2.0.0","version_type":"release","loaders":["velocity"],"date_published":"2026-12-04T00:00:00Z"},
              {"version_number":"1.5.0","version_type":"release","loaders":["paper","folia"],"date_published":"2026-11-01T00:00:00Z"},
              {"version_number":"1.4.0","version_type":"release","loaders":["paper"],"date_published":"2026-10-01T00:00:00Z"}
            ]
        """
        val checker = UpdateChecker.http(UpdateSource.Modrinth("example", loaders = listOf("paper"), apiUrl = api), "1.4.0")
        assertEquals(
            UpdateStatus.Available("1.4.0", "1.5.0", "https://modrinth.com/project/example/versions"),
            checker.real().getOrThrow(),
        )
        assertEquals("/project/example/version", requests.single())
    }

    @Test
    fun `Hangar reads the plain-text latest release, or the latest in a named channel`() = runTest {
        body = "3.0.0"
        assertEquals(
            UpdateStatus.Available("2.9", "3.0.0", "https://hangar.papermc.io/Daisy/Example"),
            UpdateChecker.http(UpdateSource.Hangar("Daisy/Example", apiUrl = api), "2.9").real().getOrThrow(),
        )
        UpdateChecker.http(UpdateSource.Hangar("Daisy/Example", channel = "Beta", apiUrl = api), "2.9").real()
        assertEquals(listOf("/projects/Example/latestrelease", "/projects/Example/latest?channel=Beta"), requests)
    }

    @Test
    fun `GitHub reads the latest release's tag and page, and a running version that is newer is up to date`() = runTest {
        body = """{"tag_name":"v1.2.0","html_url":"https://github.com/o/r/releases/tag/v1.2.0"}"""
        assertEquals(
            UpdateStatus.Available("1.1.0", "v1.2.0", "https://github.com/o/r/releases/tag/v1.2.0"),
            UpdateChecker.http(UpdateSource.GitHub("o/r", apiUrl = api), "1.1.0").real().getOrThrow(),
        )
        val newer = UpdateChecker.http(UpdateSource.GitHub("o/r", apiUrl = api), "1.3.0-SNAPSHOT")
        assertEquals(UpdateStatus.UpToDate("1.3.0-SNAPSHOT"), newer.real().getOrThrow())
    }

    @Test
    fun `a JSON document gives the version and page at their dotted paths, stepping into lists by number`() = runTest {
        body = """{"releases":[{"name":"2.1.0","links":{"download":"https://store.example/res/42/updates"}}]}"""
        val source = UpdateSource.Json(
            "$api/daisyvotes/latest.json",
            versionField = "releases.0.name",
            pageField = "releases.0.links.download",
            page = "https://store.example/res/42",
        )
        assertEquals(
            UpdateStatus.Available("2.0.0", "2.1.0", "https://store.example/res/42/updates"),
            UpdateChecker.http(source, "2.0.0").real().getOrThrow(),
        )
        assertEquals("/daisyvotes/latest.json", requests.single())
        assertEquals("127.0.0.1", source.service)
    }

    @Test
    fun `a JSON document without a page, or with one that is not a web address, links the source's page`() = runTest {
        val source = UpdateSource.Json("$api/v.json", page = "https://store.example/res/42")
        body = """{"version":3}"""
        assertEquals(
            UpdateStatus.Available("2.0.0", "3", "https://store.example/res/42"),
            UpdateChecker.http(source, "2.0.0").real().getOrThrow(),
        )
        body = """{"version":"3.1","url":"javascript:alert(1)"}"""
        assertEquals(
            UpdateStatus.Available("2.0.0", "3.1", "https://store.example/res/42"),
            UpdateChecker.http(source, "2.0.0").real().getOrThrow(),
        )
    }

    @Test
    fun `a JSON document's extra fields reach the status whether or not an update is available`() = runTest {
        val source = UpdateSource.Json("$api/v.json", extraFields = listOf("minimumSupported", "notice", "missing", "meta.channel"))
        body = """{"version":"3.0","minimumSupported":"2.4","notice":"Back up first.","meta":{"channel":"stable"}}"""
        val fields = mapOf("minimumSupported" to "2.4", "notice" to "Back up first.", "meta.channel" to "stable")
        assertEquals(fields, UpdateChecker.http(source, "2.5").real().getOrThrow().fields)
        assertEquals(UpdateStatus.UpToDate("3.0", fields), UpdateChecker.http(source, "3.0").real().getOrThrow())
    }

    @Test
    fun `a source other than a JSON document has no extra fields`() = runTest {
        body = "2.0.0"
        val status = UpdateChecker.http(UpdateSource.PlainText("$api/v.txt"), "1.0.0").real().getOrThrow()
        assertEquals(emptyMap<String, String>(), status.fields)
    }

    @Test
    fun `a JSON document without text at the version path fails as no published version`() = runTest {
        val source = UpdateSource.Json("$api/v.json", versionField = "latest.version")
        listOf("""{"latest":{}}""", """{"latest":{"version":{"major":2}}}""", """[1,2]""", "not json").forEach { answer ->
            body = answer
            val failure = UpdateChecker.http(source, "1.0.0").real().failureOrNull()
            assertTrue(failure is UpdateCheckFailed && "no published version" in failure.message, "$answer: $failure")
        }
    }

    @Test
    fun `a plain-text document is the version itself, trimmed`() = runTest {
        body = "  1.4.2\n"
        val source = UpdateSource.PlainText("$api/version.txt", page = "https://example.com/download")
        assertEquals(
            UpdateStatus.Available("1.4.1", "1.4.2", "https://example.com/download"),
            UpdateChecker.http(source, "1.4.1").real().getOrThrow(),
        )
        body = "<html>\n<body>Not found</body>\n</html>"
        assertTrue(UpdateChecker.http(source, "1.4.1").real().failureOrNull() is UpdateCheckFailed, "a page of HTML is not a version")
    }

    @Test
    fun `a custom source caches its answer like any other`() = runTest {
        body = """{"version":"1.0.0"}"""
        val checker = UpdateChecker.http(UpdateSource.Json("$api/v.json"), "1.0.0")
        checker.real()
        checker.real()
        assertEquals(1, requests.size)
    }

    @Test
    fun `a custom source needs an http address and non-blank fields`() {
        assertTrue(runCatching { UpdateSource.Json("file:///etc/passwd") }.isFailure)
        assertTrue(runCatching { UpdateSource.Json("https://example.com/v.json", versionField = "") }.isFailure)
        assertTrue(runCatching { UpdateSource.Json("https://example.com/v.json", extraFields = listOf(" ")) }.isFailure)
        assertTrue(runCatching { UpdateSource.PlainText("not a url") }.isFailure)
        assertEquals("example.com", UpdateSource.PlainText("https://example.com/v.txt").service)
    }

    @Test
    fun `an answer is cached for the cache time, so a second check sends nothing`() = runTest {
        body = "1.0.0"
        val checker = UpdateChecker.http(UpdateSource.Hangar("Daisy/Example", apiUrl = api), "1.0.0", cacheFor = 1.seconds * 3600)
        checker.real()
        checker.real()
        assertEquals(1, requests.size)
        assertEquals(UpdateStatus.UpToDate("1.0.0"), checker.last)
    }

    @Test
    fun `an error answer or an unreadable body fails without throwing and keeps the last answer`() = runTest {
        status = 500
        val checker = UpdateChecker.http(UpdateSource.GitHub("o/r", apiUrl = api), "1.0.0")
        val failure = checker.real().failureOrNull()
        assertTrue(failure is UpdateCheckFailed && failure.message.contains("HTTP 500"), failure.toString())
        status = 200
        body = "not json"
        assertTrue(checker.real().failureOrNull() is UpdateCheckFailed)
        assertEquals(null, checker.last)
    }

    @Test
    fun `the last failure is kept until a check succeeds`() = runTest {
        val checker = UpdateChecker.http(UpdateSource.PlainText("$api/v.txt"), "1.0.0", cacheFor = 1.milliseconds)
        assertEquals(null, checker.lastFailure)
        status = 503
        val failure = checker.real().failureOrNull()
        assertEquals(failure, checker.lastFailure)
        assertTrue(checker.lastFailure is UpdateCheckFailed)
        status = 200
        body = "1.0.0"
        checker.real().getOrThrow()
        assertEquals(null, checker.lastFailure)
        assertEquals(UpdateStatus.UpToDate("1.0.0"), checker.last)
    }

    @Test
    fun `a source that does not answer in time is a timeout, not a hung coroutine`() = runTest {
        stall = 2_000
        body = "1.0.0"
        val checker = UpdateChecker.http(UpdateSource.Hangar("Daisy/Example", apiUrl = api), "1.0.0", requestTimeout = 200.milliseconds)
        val failure = checker.real().failureOrNull()
        assertTrue(failure is SculkFailure.Timeout || failure is UpdateCheckFailed, failure.toString())
    }

    @Test
    fun `a malformed repository or Hangar project is a programming error`() {
        assertTrue(runCatching { UpdateSource.GitHub("not a repo") }.isFailure)
        assertTrue(runCatching { UpdateSource.Hangar("../etc") }.isFailure)
    }
}
