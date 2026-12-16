@file:OptIn(SculkExperimental::class)

package studio.sculk.testkit

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import net.kyori.adventure.text.Component
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.connection.CookieCodec
import studio.sculk.connection.CookieSigner
import studio.sculk.connection.LoginDecision
import studio.sculk.connection.PreloadKey
import studio.sculk.connection.Route
import studio.sculk.connection.RoutingPlayer
import studio.sculk.connection.StepResult
import studio.sculk.connection.TransferTarget
import studio.sculk.getOrThrow
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class FakeConnectionsTest {
    private val steve = UUID.randomUUID()
    private val signer = CookieSigner.of(Secret("s".repeat(40))).getOrThrow()

    @Test
    fun `a signed cookie round-trips and a client's forgery is refused`() = runTest {
        val clients = FakeConnections("Lobby")
        clients.connect(steve)
        val token = clients.key("token", signer.signed(CookieCodec.utf8, 5.minutes))
        assertEquals(SculkResult.ok(), clients.store(steve, token, "vip"))
        assertEquals(SculkResult.success("vip"), clients.read(steve, token))
        clients.forgeCookie(steve, token.asString, "vip".toByteArray())
        assertInstanceOf(SculkFailure.InvalidInput::class.java, clients.read(steve, token))
    }

    @Test
    fun `a silent client times out a read in virtual time`() = runTest {
        val clients = FakeConnections()
        clients.connect(steve)
        clients.silent += steve
        assertInstanceOf(SculkFailure.Timeout::class.java, clients.read(steve, clients.key("x", CookieCodec.utf8), 2.seconds))
    }

    @Test
    fun `a client keeps its cookies through a transfer and loses them when it quits`() {
        val clients = FakeConnections()
        val bytes = "kept".toByteArray()
        clients.connect(steve)
        clients.forgeCookie(steve, "test:token", bytes)
        clients.transfer(steve, TransferTarget.of("hub.example.net").getOrThrow())
        clients.disconnect(steve)
        assertArrayEquals(bytes, clients.clientCookie(steve, "test:token"), "read at login, before the player joins")
        assertEquals(null, clients.info(steve))
        clients.connect(steve)
        assertArrayEquals(bytes, clients.clientCookie(steve, "test:token"))
        clients.disconnect(steve)
        assertEquals(null, clients.clientCookie(steve, "test:token"))
        clients.connect(steve)
        assertEquals(null, clients.clientCookie(steve, "test:token"))
    }

    @Test
    fun `a transfer to a disconnected player is refused and a connected one is recorded`() {
        val clients = FakeConnections()
        val target = TransferTarget.of("hub.example.net").getOrThrow()
        assertInstanceOf(SculkFailure.InvalidInput::class.java, clients.transfer(steve, target))
        clients.connect(steve)
        clients.transfer(steve, target)
        assertEquals(listOf(steve to target), clients.transfers)
    }

    @Test
    fun `a login gate reads a cookie the client brought`() = runTest {
        val clients = FakeConnections("Lobby")
        clients.connect(steve)
        val token = clients.key("token", signer.signed(CookieCodec.utf8, 5.minutes))
        clients.store(steve, token, "returning")
        val gates = FakeLoginGates(backgroundScope, cookies = clients)
        val seen = PreloadKey<String>("seen")
        gates.preload(seen) { attempt -> attempt.readCookie(token).getOrThrow() ?: "new" }
        assertEquals(LoginDecision.Allow, gates.attempt("Steve", steve))
        assertEquals("returning", gates.preloaded(steve, seen))
    }

    @Test
    fun `a slow preload times out in virtual time and refuses the login`() = runTest {
        val gates = FakeLoginGates(backgroundScope)
        gates.preload(PreloadKey<String>("profile"), timeout = 3.seconds) {
            delay(10.seconds)
            "never"
        }
        assertInstanceOf(LoginDecision.Deny::class.java, gates.attempt("Steve"))
        assertEquals(0, gates.heldCount)
    }

    @Test
    fun `configuration steps can disconnect a player`() = runTest {
        val clients = FakeConnections()
        clients.connect(steve)
        val steps = FakeConfigurationSteps(backgroundScope)
        steps.step("rules") { StepResult.Disconnect(Component.text("Rules declined")) }
        assertInstanceOf(StepResult.Disconnect::class.java, steps.configure(FakeConfiguringPlayer(steve, "Steve", clients)))
    }

    @Test
    fun `a down server in the initial chain falls through to the next`() = runTest {
        val proxy = FakeProxyRouting(backgroundScope, mapOf("event" to false, "lobby" to true, "limbo" to true), tryOrder = listOf("limbo"))
        proxy.initial { Route.To(listOf("event", "lobby")) }
        val player = RoutingPlayer(steve, "Steve", null)
        assertEquals(FakeProxyRouting.Outcome.Connected("lobby"), proxy.join(player))
        proxy.setUp("lobby", false)
        proxy.onKick { Route.To(listOf("lobby", "limbo")) }
        assertEquals(FakeProxyRouting.Outcome.Connected("limbo"), proxy.kick(player))
    }

    @Test
    fun `a player who leaves takes their links and settings with them`() {
        val clients = FakeConnections()
        clients.connect(steve)
        clients.disconnect(steve)
        assertNull(clients.info(steve))
        assertNull(clients.linksOf(steve))
    }
}
