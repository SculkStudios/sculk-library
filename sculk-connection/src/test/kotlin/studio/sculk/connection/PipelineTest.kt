package studio.sculk.connection

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.kyori.adventure.text.Component
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.runtime.SculkLog
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class PipelineTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val logged = CopyOnWriteArrayList<String>()
    private val log = object : SculkLog {
        override fun info(message: String) {
            logged += message
        }

        override fun warn(message: String, cause: Throwable?) {
            logged += message
        }

        override fun error(message: String, cause: Throwable?) {
            logged += message
        }
    }
    private val login = LoginPipeline(scope, log, Dispatchers.IO)
    private val steve = UUID.randomUUID()

    @AfterEach
    fun close() = scope.cancel()

    private fun connection(id: UUID = steve, name: String = "Steve") = object : LoginConnection {
        override val playerId: UUID = id
        override val name: String = name
        override val address: InetAddress? = null
        override val virtualHost: String? = null
        override val transferred: Boolean = false

        override suspend fun readCookie(key: String): SculkResult<ByteArray?> = SculkFailure.UnsupportedCapability("cookies", "test")
    }

    @Test
    fun `gates see preloaded values and the first deny refuses`() = runBlocking {
        val rank = PreloadKey<String>("rank")
        login.preload(rank) { attempt -> if (attempt.name == "Steve") "banned" else "member" }
        login.gate("bans") { attempt ->
            if (attempt.preloaded(rank) == "banned") LoginDecision.Deny(Component.text("Banned")) else LoginDecision.Allow
        }
        assertInstanceOf(LoginDecision.Deny::class.java, login.admit(connection()))
        val alex = UUID.randomUUID()
        assertEquals(LoginDecision.Allow, login.admit(connection(alex, "Alex")))
        assertEquals("member", login.preloaded(alex, rank))
    }

    @Test
    fun `a preload that blocks its thread past the timeout refuses on time and releases its late value`() = runBlocking {
        val released = CopyOnWriteArrayList<String>()
        val profile = PreloadKey<String>("profile") { released += it }
        login.preload(profile, timeout = 200.milliseconds) {
            Thread.sleep(700)
            "late profile"
        }
        val started = System.nanoTime()
        val decision = login.admit(connection())
        val tookMillis = (System.nanoTime() - started) / 1_000_000
        assertInstanceOf(LoginDecision.Deny::class.java, decision)
        assertTrue(tookMillis < 600, "refused after $tookMillis ms")
        delay(900)
        assertEquals(listOf("late profile"), released)
        assertNull(login.preloaded(steve, profile))
    }

    @Test
    fun `a gate or preload whose own timeout fires counts as failed, so it refuses unless told to allow`() = runBlocking {
        val bans = login.gate("bans") {
            withTimeout(10.milliseconds) { delay(5.seconds) }
            LoginDecision.Allow
        }
        assertInstanceOf(LoginDecision.Deny::class.java, login.admit(connection()))
        bans.close()
        val rank = login.preload(PreloadKey<String>("rank")) { withTimeout(10.milliseconds) { awaitCancellation() } }
        assertInstanceOf(LoginDecision.Deny::class.java, login.admit(connection()))
        rank.close()
        login.gate("hints", onFailure = OnFailure.Allow) { withTimeout(10.milliseconds) { awaitCancellation() } }
        assertEquals(LoginDecision.Allow, login.admit(connection()))
        assertTrue(logged.any { "'bans'" in it && "refusing" in it }, "$logged")
    }

    @Test
    fun `a step whose own timeout fires disconnects the player`(): Unit = runBlocking {
        val steps = StepPipeline(scope, Dispatchers.IO, log, StepPhase.CONFIGURATION)
        steps.step("rules") { withTimeout(10.milliseconds) { awaitCancellation() } }
        assertInstanceOf(StepResult.Disconnect::class.java, steps.run(player()))
    }

    @Test
    fun `a login cancelled while a gate runs releases what was preloaded, once`() = runBlocking {
        val released = CopyOnWriteArrayList<String>()
        val reached = CompletableDeferred<Unit>()
        login.preload(PreloadKey<String>("profile") { released += it }) { "profile" }
        login.gate("slow", timeout = 10.seconds) {
            reached.complete(Unit)
            awaitCancellation()
        }
        val admitting = scope.async { login.admit(connection()) }
        reached.await()
        admitting.cancelAndJoin()
        login.releaseAll()
        assertEquals(listOf("profile"), released)
        assertEquals(0, login.heldCount)
    }

    @Test
    fun `the first refusing preload decides without waiting for slower ones and their values are released`() = runBlocking {
        val released = CopyOnWriteArrayList<String>()
        login.preload(PreloadKey<String>("quick"), timeout = 100.milliseconds) {
            delay(5.seconds)
            "never"
        }
        login.preload(PreloadKey<String>("slow", { released += it }), onFailure = OnFailure.Allow, timeout = 5.seconds) {
            Thread.sleep(600)
            "slow value"
        }
        val started = System.nanoTime()
        assertInstanceOf(LoginDecision.Deny::class.java, login.admit(connection()))
        val tookMillis = (System.nanoTime() - started) / 1_000_000
        assertTrue(tookMillis < 500, "refused after $tookMillis ms")
        delay(900)
        assertEquals(listOf("slow value"), released)
    }

    @Test
    fun `a value whose load is cancelled between returning it and finishing is released, once`() = runBlocking {
        val released = CopyOnWriteArrayList<String>()
        val returning = CompletableDeferred<Unit>()
        login.preload(PreloadKey<String>("profile") { released += it }, timeout = 10.seconds) {
            // The load's job waits for this child, so it is still unfinished once the value is out.
            CoroutineScope(currentCoroutineContext()).launch { awaitCancellation() }
            returning.complete(Unit)
            "profile"
        }
        val admitting = scope.async { login.admit(connection()) }
        returning.await()
        delay(50)
        admitting.cancelAndJoin()
        assertEquals(listOf("profile"), released)
        login.releaseAll()
        assertEquals(listOf("profile"), released)
    }

    @Test
    fun `a failing preload with allow on failure lets the player in without the value`() = runBlocking {
        val cosmetics = PreloadKey<String>("cosmetics")
        login.preload(cosmetics, onFailure = OnFailure.Allow) { error("database down") }
        assertEquals(LoginDecision.Allow, login.admit(connection()))
        assertNull(login.preloaded(steve, cosmetics))
        assertTrue(logged.any { "cosmetics" in it && "letting them in" in it }, logged.toString())
    }

    @Test
    fun `a denied login releases what was loaded for it`() = runBlocking {
        val released = CopyOnWriteArrayList<String>()
        val profile = PreloadKey<String>("profile") { released += it }
        login.preload(profile) { "profile" }
        login.gate("closed") { LoginDecision.Deny(Component.text("Closed")) }
        login.admit(connection())
        assertEquals(listOf("profile"), released)
        assertEquals(0, login.heldCount)
    }

    @Test
    fun `a player who never joins has their data released when the connection closes`() = runBlocking {
        val released = CopyOnWriteArrayList<String>()
        val profile = PreloadKey<String>("profile") { released += it }
        login.preload(profile) { "profile" }
        login.admit(connection())
        assertEquals("profile", login.preloaded(steve, profile))
        login.closed(steve)
        login.closed(steve)
        assertEquals(listOf("profile"), released)
    }

    @Test
    fun `a second login keeps what it loaded when the older session of the same player closes`() = runBlocking {
        val released = CopyOnWriteArrayList<String>()
        val logins = AtomicInteger()
        val profile = PreloadKey<String>("profile") { released += it }
        login.preload(profile) { "login ${logins.incrementAndGet()}" }
        login.admit(connection())
        login.joined(steve)

        // The same player logs in again; the server closes the first session before the second joins.
        login.admit(connection())
        login.closed(steve)
        assertEquals(listOf("login 1"), released)
        assertEquals("login 2", login.preloaded(steve, profile))
        assertEquals(1, login.heldCount)

        login.joined(steve)
        login.closed(steve)
        assertEquals(listOf("login 1", "login 2"), released)
        assertEquals(0, login.heldCount)
    }

    @Test
    fun `a second login refused while the player is online releases only what it loaded itself`() = runBlocking {
        val released = CopyOnWriteArrayList<String>()
        val logins = AtomicInteger()
        val profile = PreloadKey<String>("profile") { released += it }
        login.preload(profile) { "login ${logins.incrementAndGet()}" }
        login.admit(connection())
        login.joined(steve)

        // Let in here, then refused by the server, which is full; the first session plays on.
        login.admit(connection())
        login.closed(steve, online = true)
        assertEquals(listOf("login 2"), released)
        assertEquals("login 1", login.preloaded(steve, profile))

        // Refused before this pipeline let it in, so nothing of it is held.
        login.closed(steve, online = true)
        assertEquals("login 1", login.preloaded(steve, profile))

        login.closed(steve)
        assertEquals(listOf("login 2", "login 1"), released)
    }

    @Test
    fun `closing a login by its connection releases that login and no other of the same player`() = runBlocking {
        val released = CopyOnWriteArrayList<String>()
        val logins = AtomicInteger()
        val profile = PreloadKey<String>("profile") { released += it }
        login.preload(profile) { "login ${logins.incrementAndGet()}" }
        val first = connection()
        val second = connection()
        login.admit(first)
        login.admit(second)

        login.closed(second)
        login.closed(second)
        assertEquals(listOf("login 2"), released)
        assertEquals("login 1", login.preloaded(steve, profile))

        login.closed(first)
        assertEquals(listOf("login 2", "login 1"), released)
    }

    @Test
    fun `steps run by order then by registration and stop at the first disconnect`() = runBlocking {
        val steps = StepPipeline(scope, Dispatchers.IO, log, StepPhase.CONFIGURATION)
        val ran = CopyOnWriteArrayList<String>()
        steps.step("rules", order = 10) {
            ran += "rules"
            StepResult.Disconnect(Component.text("Declined"))
        }
        steps.step("profile", order = 0) {
            ran += "profile"
            StepResult.Continue
        }
        steps.step("pack", order = 0) {
            ran += "pack"
            StepResult.Continue
        }
        steps.step("never", order = 20) {
            ran += "never"
            StepResult.Continue
        }
        val result = steps.run(player())
        assertInstanceOf(StepResult.Disconnect::class.java, result)
        assertEquals(listOf("profile", "pack", "rules"), ran)
    }

    @Test
    fun `a step past its timeout disconnects with the default reason`() = runBlocking {
        val steps = StepPipeline(scope, Dispatchers.IO, log, StepPhase.CONFIGURATION)
        steps.step("slow", timeout = 100.milliseconds) {
            delay(5.seconds)
            StepResult.Continue
        }
        val result = steps.run(player()) as StepResult.Disconnect
        assertEquals(OnFailure.DEFAULT_REASON, result.reason)
    }

    @Test
    fun `a route chain falls through servers that fail to connect`() = runBlocking {
        val routing = RoutingPipeline(scope, Dispatchers.IO, log)
        routing.addInitial(1.seconds) { Route.To(listOf("event", "lobby-1", "lobby-2")) }
        val player = RoutingPlayer(steve, "Steve", null)
        val known = setOf("event", "lobby-1", "lobby-2")::contains
        assertEquals(listOf("event"), (routing.initialRoute(player, known) as Route.To).servers)
        val next = routing.kickRoute(KickContext(player, "event", null, duringConnect = true), known) as Route.To
        assertEquals(listOf("lobby-1"), next.servers)
        val last = routing.kickRoute(KickContext(player, "lobby-1", null, duringConnect = true), known) as Route.To
        assertEquals(listOf("lobby-2"), last.servers)
        assertEquals(Route.Default, routing.kickRoute(KickContext(player, "lobby-2", null, duringConnect = true), known))
    }

    private fun player() = object : ConfiguringPlayer {
        override val playerId: UUID = steve
        override val name: String = "Steve"
        override val audience = net.kyori.adventure.audience.Audience.empty()
        override val clientBrand: String? = null
        override val isConnected: Boolean = true

        override fun <T : Any> preloaded(key: PreloadKey<T>): T? = null

        override suspend fun <T : Any> readCookie(key: CookieKey<T>): SculkResult<T?> = SculkResult.success(null)

        override fun <T : Any> storeCookie(key: CookieKey<T>, value: T): SculkResult<Unit> = SculkResult.ok()
    }
}
