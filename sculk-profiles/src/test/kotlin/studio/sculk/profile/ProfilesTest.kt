package studio.sculk.profile

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.execution.SculkScope
import studio.sculk.failureOrNull
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import java.net.InetSocketAddress
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Lookups against a real loopback HTTP server that answers as Mojang's endpoints do. */
class ProfilesTest {
    private val notch = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5")
    private val jeb = UUID.fromString("853c80ef-3c37-49fd-aa49-938b674adae6")
    private val accounts = mapOf("notch" to (notch to "Notch"), "jeb_" to (jeb to "jeb_"))
    private val texture = Base64.getEncoder().encodeToString(
        """{"textures":{"SKIN":{"url":"http://textures.minecraft.net/texture/abc","metadata":{"model":"slim"}}}}""".toByteArray(),
    )

    private val requests = CopyOnWriteArrayList<String>()
    private val bodies = CopyOnWriteArrayList<String>()
    private val overrides = ConcurrentHashMap<String, (HttpExchange) -> Unit>()

    @Volatile
    private var stall = 0L

    private val handlers = Executors.newFixedThreadPool(2)
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = handlers
        createContext("/") { exchange ->
            val path = exchange.requestURI.path
            requests += "${exchange.requestMethod} $path"
            Thread.sleep(stall)
            val override = overrides.remove(path)
            if (override != null) override(exchange) else answer(exchange, path)
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"
    private val settings = ProfileSettings(apiUrl = base, sessionUrl = base, requestTimeout = 5.seconds)
    private val scope = SculkScope.root("plugin", FakeExecutor()) { throw it }

    @AfterEach
    fun stop() {
        scope.close()
        server.stop(0)
        handlers.shutdownNow()
    }

    private fun answer(exchange: HttpExchange, path: String) {
        when {
            path.startsWith("/users/profiles/minecraft/") -> {
                val account = accounts[path.substringAfterLast('/').lowercase()]
                if (account == null) {
                    send(exchange, 404, """{"errorMessage":"Couldn't find any profile with name"}""")
                } else {
                    send(exchange, 200, """{"id":"${account.first.hex()}","name":"${account.second}"}""")
                }
            }

            path == "/profiles/minecraft" -> {
                val asked = exchange.requestBody.readAllBytes().decodeToString().also { bodies += it }
                val names = Regex("\"([^\"]+)\"").findAll(asked).map { it.groupValues[1].lowercase() }.toList()
                val found = names.mapNotNull { accounts[it] }.joinToString(",") { """{"id":"${it.first.hex()}","name":"${it.second}"}""" }
                send(exchange, 200, "[$found]")
            }

            path.startsWith("/session/minecraft/profile/") -> {
                val account = accounts.values.firstOrNull { it.first.hex() == path.substringAfterLast('/') }
                if (account == null) {
                    send(exchange, 204, "")
                } else {
                    val properties = """[{"name":"textures","value":"$texture","signature":"sig"}]"""
                    send(exchange, 200, """{"id":"${account.first.hex()}","name":"${account.second}","properties":$properties}""")
                }
            }

            else -> send(exchange, 500, "")
        }
    }

    private fun send(exchange: HttpExchange, status: Int, body: String, headers: Map<String, String> = emptyMap()) {
        headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
        val bytes = body.toByteArray()
        exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        exchange.responseBody.use { if (bytes.isNotEmpty()) it.write(bytes) }
    }

    private fun UUID.hex() = toString().replace("-", "")

    // The lookups take real time over a socket, so they run on a real dispatcher with real timeouts.
    private suspend fun <T> real(block: suspend () -> T): T = withContext(Dispatchers.Default) { block() }

    @Test
    fun `a name finds its UUID ignoring case, and the answer is cached`() = runTest {
        val profiles = Profiles.open(scope, settings)
        assertEquals(notch, real { profiles.findId("notch") }.getOrThrow())
        assertEquals(notch, real { profiles.findId("NOTCH") }.getOrThrow())
        assertEquals(listOf("GET /users/profiles/minecraft/notch"), requests)
    }

    @Test
    fun `a name no account has is null, remembered, and a name that cannot exist never reaches Mojang`() = runTest {
        val profiles = Profiles.open(scope, settings)
        assertNull(real { profiles.findId("nobody_here") }.getOrThrow())
        assertNull(real { profiles.findId("nobody_here") }.getOrThrow())
        assertNull(real { profiles.findId("../../etc") }.getOrThrow())
        assertNull(real { profiles.findId("seventeen_letters") }.getOrThrow())
        assertEquals(1, requests.size)
    }

    @Test
    fun `a UUID finds the account's name and signed skin textures`() = runTest {
        val profiles = Profiles.open(scope, settings)
        val profile = real { profiles.findProfile(jeb) }.getOrThrow()
        assertEquals("jeb_", profile?.name)
        assertEquals(SkinTextures(texture, "sig"), profile?.textures)
        assertEquals("http://textures.minecraft.net/texture/abc", profile?.textures?.skinUrl)
        assertTrue(profile?.textures?.slim == true)
        assertEquals("jeb_", real { profiles.findName(jeb) }.getOrThrow())
        assertNull(real { profiles.findProfile(UUID.randomUUID()) }.getOrThrow())
        assertEquals(2, requests.size, "findName reuses the cached profile")
    }

    @Test
    fun `a profile found by name goes through the name and then the session server`() = runTest {
        val profiles = Profiles.open(scope, settings)
        assertEquals(notch, real { profiles.findProfile("Notch") }.getOrThrow()?.id)
        assertEquals(listOf("GET /users/profiles/minecraft/notch", "GET /session/minecraft/profile/${notch.hex()}"), requests)
    }

    @Test
    fun `a batch asks Mojang ten names at a time and leaves out names nobody has`() = runTest {
        val profiles = Profiles.open(scope, settings)
        val names = listOf("Notch", "JEB_") + (1..10).map { "ghost$it" } + "not a name"
        val found = real { profiles.findIds(names) }.getOrThrow()
        assertEquals(mapOf("Notch" to notch, "JEB_" to jeb), found)
        assertEquals(2, requests.size)
        assertEquals(listOf(10, 2), bodies.map { body -> Regex("\"").findAll(body).count() / 2 })
        assertEquals(notch, real { profiles.findId("notch") }.getOrThrow(), "batch answers are cached per name")
        assertEquals(2, requests.size)
    }

    @Test
    fun `the index answers before Mojang is asked`() = runTest {
        val local = MojangProfile(UUID.randomUUID(), "Local", SkinTextures("value", null))
        val profiles = Profiles.open(scope, settings, ProfileIndex.of(listOf(local)))
        assertEquals(local.id, real { profiles.findId("local") }.getOrThrow())
        assertEquals("Local", real { profiles.findName(local.id) }.getOrThrow())
        assertEquals(local, real { profiles.findProfile(local.id) }.getOrThrow())
        assertEquals(mapOf("LOCAL" to local.id, "Notch" to notch), real { profiles.findIds(listOf("LOCAL", "Notch")) }.getOrThrow())
        assertEquals(listOf("POST /profiles/minecraft"), requests)
    }

    @Test
    fun `a rate limit with a short Retry-After is waited out and the lookup retried`() = runTest {
        overrides["/users/profiles/minecraft/notch"] = { send(it, 429, "", mapOf("Retry-After" to "1")) }
        val profiles = Profiles.open(scope, settings)
        assertEquals(notch, real { profiles.findId("notch") }.getOrThrow())
        assertEquals(2, requests.size)
    }

    @Test
    fun `a rate limit longer than the caller may wait fails at once and says when to retry`() = runTest {
        overrides["/users/profiles/minecraft/notch"] = { send(it, 429, "", mapOf("Retry-After" to "120")) }
        val profiles = Profiles.open(scope, settings)
        val failure = real { profiles.findId("notch") }.failureOrNull()
        assertInstanceOf(ProfileLookupFailed::class.java, failure)
        assertTrue(((failure as ProfileLookupFailed).retryAfter ?: 0.seconds) > 100.seconds, failure.toString())
        assertTrue(failure.describe().contains("try again"), failure.describe())
        val next = real { profiles.findId("jeb_") }.failureOrNull()
        assertInstanceOf(ProfileLookupFailed::class.java, next)
        assertEquals(1, requests.size, "a blocked lookup sends nothing")
    }

    @Test
    fun `a lookup waiting out a short rate limit sends nothing once another lookup was told to wait longer`() = runTest {
        checkExtension(firstSeconds = 1, extendedSeconds = 120)
    }

    @Test
    fun `a short extension cannot spend the same lookup's wait allowance twice`() = runTest {
        checkExtension(firstSeconds = 4, extendedSeconds = 7)
    }

    private suspend fun checkExtension(firstSeconds: Int, extendedSeconds: Int) {
        val clock = FakeClock()
        val inFlight = CountDownLatch(1)
        val sleeping = CountDownLatch(1)
        overrides["/users/profiles/minecraft/notch"] = {
            check(inFlight.await(5, TimeUnit.SECONDS))
            send(it, 429, "", mapOf("Retry-After" to firstSeconds.toString()))
        }
        overrides["/users/profiles/minecraft/jeb_"] = {
            inFlight.countDown()
            check(sleeping.await(5, TimeUnit.SECONDS))
            send(it, 429, "", mapOf("Retry-After" to extendedSeconds.toString()))
        }
        real {
            coroutineScope {
                val extended = CompletableDeferred<Unit>()
                val api = MojangApi(settings, clock) { wait ->
                    sleeping.countDown()
                    extended.await()
                    clock.advance(wait)
                }
                val short = async { api.id("notch") }
                val long = try {
                    api.id("jeb_")
                } finally {
                    extended.complete(Unit)
                }
                assertEquals(extendedSeconds.seconds, (long.failureOrNull() as ProfileLookupFailed).retryAfter)
                assertEquals((extendedSeconds - firstSeconds).seconds, (short.await().failureOrNull() as ProfileLookupFailed).retryAfter)
            }
        }
        assertEquals(2, requests.size, requests.toString())
    }

    @Test
    fun `repeated short rate limits share one wait allowance`() = runTest {
        val clock = FakeClock()
        val path = "/users/profiles/minecraft/notch"
        val limited: (HttpExchange) -> Unit = { send(it, 429, "", mapOf("Retry-After" to "4")) }
        overrides[path] = {
            overrides[path] = limited
            limited(it)
        }
        val api = MojangApi(settings, clock) { clock.advance(it) }
        val failure = real { api.id("notch") }.failureOrNull() as ProfileLookupFailed
        assertEquals(4.seconds, failure.retryAfter)
        assertEquals(4.seconds.inWholeNanoseconds, clock.monotonicNanos())
        assertEquals(2, requests.size)
    }

    @Test
    fun `an error answer fails with its status and is not cached`() = runTest {
        overrides["/users/profiles/minecraft/notch"] = { send(it, 503, "") }
        val profiles = Profiles.open(scope, settings)
        val failure = real { profiles.findId("notch") }.failureOrNull()
        assertTrue(failure is ProfileLookupFailed && failure.message.contains("HTTP 503"), failure.toString())
        assertEquals(notch, real { profiles.findId("notch") }.getOrThrow())
    }

    @Test
    fun `an unreadable answer is a failure, not a missing account`() = runTest {
        overrides["/users/profiles/minecraft/notch"] = { send(it, 200, "<html>maintenance</html>") }
        val profiles = Profiles.open(scope, settings)
        assertInstanceOf(ProfileLookupFailed::class.java, real { profiles.findId("notch") }.failureOrNull())
    }

    @Test
    fun `a server that does not answer in time is a timeout, not a hung coroutine`() = runTest {
        stall = 2_000
        val profiles = Profiles.open(scope, ProfileSettings(apiUrl = base, sessionUrl = base, requestTimeout = 300.milliseconds))
        val failure = real { profiles.findId("notch") }.failureOrNull()
        assertTrue(failure is SculkFailure.Timeout || failure is ProfileLookupFailed, failure.toString())
    }

    @Test
    fun `lookups fail as closed once the scope that owns them closes`() = runTest {
        val profiles = Profiles.open(scope, settings)
        scope.close()
        assertInstanceOf(SculkFailure.Closed::class.java, real { profiles.findId("notch") }.failureOrNull())
        assertInstanceOf(SculkFailure.Closed::class.java, real { profiles.findProfile(notch) }.failureOrNull())
    }

    @Test
    fun `settings refuse URLs that are not http and durations that are not positive`() = runTest {
        assertTrue(runCatching { ProfileSettings(apiUrl = "file:///etc/passwd") }.isFailure)
        assertTrue(runCatching { ProfileSettings(requestTimeout = 0.seconds) }.isFailure)
        assertTrue(runCatching { ProfileSettings(maximumSize = 0) }.isFailure)
    }
}
