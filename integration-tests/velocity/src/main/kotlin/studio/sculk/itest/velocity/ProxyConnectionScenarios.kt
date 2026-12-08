package studio.sculk.itest.velocity

import com.google.gson.JsonParser
import com.velocitypowered.api.proxy.server.ServerInfo
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.connection.CookieCodec
import studio.sculk.connection.CookieSigner
import studio.sculk.connection.LinkType
import studio.sculk.connection.LoginDecision
import studio.sculk.connection.Motd
import studio.sculk.connection.PingResponse
import studio.sculk.connection.Route
import studio.sculk.connection.ServerLinks
import studio.sculk.connection.StepResult
import studio.sculk.connection.TransferTarget
import studio.sculk.connection.velocity.VelocityConnections
import studio.sculk.execution.delayTicks
import studio.sculk.execution.withAsync
import studio.sculk.getOrThrow
import studio.sculk.itest.bot.BotDriver
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * `VelocityConnections` on the real proxy with the real client: a gate refusal, an initial route
 * whose first server is registered but stopped, configuration steps, a signed cookie stored and read
 * through the proxy, server links, a transfer and a raw status ping answered by the proxy.
 */
internal class ProxyConnectionScenarios(private val plugin: VelocityThreadingPlugin, private val connections: VelocityConnections) {
    private val proxy get() = plugin.proxyServer
    private val plain = PlainTextComponentSerializer.plainText()
    private val steps = CopyOnWriteArrayList<String>()

    suspend fun run() {
        // Registered but never started: the route must fall through it.
        val down = ServerInfo("down", InetSocketAddress("127.0.0.1", DOWN_PORT))
        proxy.registerServer(down)
        val handles = listOf(
            connections.login.gate("proxy-allow-list") { attempt ->
                if (attempt.name == "GateBot") LoginDecision.Deny(Component.text("Not on the proxy list")) else LoginDecision.Allow
            },
            connections.routing.initial { player -> if (player.name == "RouteBot") Route.To(listOf("down", "lobby")) else Route.Default },
            connections.steps.step("welcome") { player ->
                if (player.name == "RouteBot") steps += "welcome:${player.clientBrand}"
                StepResult.Continue
            },
            connections.ping { request ->
                if (request.virtualHost != "proxy.sculk.test") return@ping PingResponse.UNCHANGED
                PingResponse(description = Motd().render(listOf("Proxy <name>"), mapOf("name" to "<bold>x</bold>")), maxPlayers = 4242)
            },
        )
        connections.links.global(ServerLinks.builder().link(LinkType.STATUS, "https://status.sculk.studio").build().getOrThrow())
        try {
            scenarios()
        } catch (failure: Exception) {
            // Recorded, not thrown: the network suite still has to stop its backends.
            plugin.scenario("connection-scenarios-completed") { "FAIL: ${failure::class.simpleName}: ${failure.message}" }
        } finally {
            handles.forEach(SculkHandle::close)
            connections.links.global(ServerLinks.NONE)
            proxy.unregisterServer(down)
        }
    }

    private suspend fun scenarios() {
        delayTicks(80)
        plugin.scenario("connection-a-proxy-gate-refuses-with-its-message", timeout = 60.seconds) {
            val gone = withAsync { BotDriver("GateBot", proxy.boundAddress.port).use { it.await("DISCONNECTED", 45) } }
            plugin.check(gone.fields[0] == "Not on the proxy list") { "disconnected ${gone.fields}" }
        }
        plugin.scenario("connection-a-status-ping-gets-the-proxy-motd") {
            val json = JsonParser.parseString(withAsync { statusPing("proxy.sculk.test") }).asJsonObject
            val description = plain.serialize(GsonComponentSerializer.gson().deserializeFromTree(json.get("description")))
            val max = json.getAsJsonObject("players").get("max").asInt
            plugin.check(description == "Proxy <bold>x</bold>" && max == 4242) { "description '$description', max $max" }
        }
        // Velocity refuses a second login from one address within login-ratelimit (3 s here).
        delayTicks(80)
        val bot = withAsync { BotDriver("RouteBot", proxy.boundAddress.port) }
        try {
            plugin.scenario("connection-the-initial-chain-skips-a-stopped-server", timeout = 120.seconds) {
                withAsync { bot.await("JOINED", 90) }
                val server = proxy.getPlayer("RouteBot").flatMap { it.currentServer }.map { it.serverInfo.name }.orElse(null)
                plugin.check(server == "lobby") { "RouteBot is on $server" }
            }
            val id = proxy.getPlayer("RouteBot").map { it.uniqueId }.orElse(null) ?: error("RouteBot never reached the proxy")
            plugin.scenario("connection-configuration-steps-run-on-the-proxy") {
                plugin.check(steps.size == 1 && steps[0].startsWith("welcome:")) { "steps $steps" }
            }
            plugin.scenario("connection-links-reach-the-client-through-the-proxy") {
                val links = withAsync { bot.await("LINKS", 20) { "https://status.sculk.studio" in it.fields[0] } }
                plugin.check(links.fields[0] == "STATUS=https://status.sculk.studio") { "links ${links.fields}" }
            }
            plugin.scenario("connection-a-signed-cookie-round-trips-through-the-proxy") {
                val signer = CookieSigner.of(Secret("proxy-connection-secret-".repeat(2))).getOrThrow()
                val token = connections.cookieKey("token", signer.signed(CookieCodec.utf8, 5.minutes))
                val stored = connections.cookies.store(id, token, "proxy-vip")
                withAsync { bot.await("COOKIESTORE", 20) { it.fields[0] == token.asString } }
                val read = connections.cookies.read(id, token)
                withAsync { bot.setCookie(token.asString, "proxy-vip".toByteArray()) }
                // The client takes the line on stdin with no acknowledgement; give it a moment before asking.
                delayTicks(10)
                val forged = connections.cookies.read(id, token)
                plugin.check(stored == SculkResult.ok() && read == SculkResult.success("proxy-vip") && forged !is SculkResult.Success) {
                    "stored $stored, read $read, forged $forged"
                }
            }
            plugin.scenario("connection-a-transfer-sends-the-host-and-port") {
                val sent = connections.transfers.transfer(id, TransferTarget.of("play.example.net", 25570).getOrThrow())
                val packet = withAsync { bot.await("TRANSFER", 20) }
                plugin.check(sent == SculkResult.ok() && packet.fields == listOf("play.example.net", "25570")) { "sent $sent, packet ${packet.fields}" }
            }
        } finally {
            withAsync { bot.close() }
        }
    }

    private fun statusPing(host: String): String = Socket().use { socket ->
        val port = proxy.boundAddress.port
        socket.connect(InetSocketAddress("127.0.0.1", port), 5_000)
        socket.soTimeout = 10_000
        val handshake = ByteArrayOutputStream().apply {
            varInt(0x00)
            varInt(STATUS_PROTOCOL)
            val bytes = host.toByteArray()
            varInt(bytes.size)
            write(bytes)
            write(port shr 8)
            write(port and 0xFF)
            varInt(1)
        }.toByteArray()
        val out = socket.getOutputStream()
        out.write(ByteArrayOutputStream().apply { varInt(handshake.size) }.toByteArray() + handshake)
        out.write(byteArrayOf(1, 0x00))
        out.flush()
        val input = DataInputStream(socket.getInputStream())
        input.varInt()
        check(input.varInt() == 0x00) { "not a status response" }
        ByteArray(input.varInt()).also(input::readFully).toString(Charsets.UTF_8)
    }

    private fun ByteArrayOutputStream.varInt(value: Int) {
        var rest = value
        while (rest and 0x7F.inv() != 0) {
            write((rest and 0x7F) or 0x80)
            rest = rest ushr 7
        }
        write(rest)
    }

    private fun DataInputStream.varInt(): Int {
        var value = 0
        for (shift in 0 until 35 step 7) {
            val byte = readUnsignedByte()
            value = value or ((byte and 0x7F) shl shift)
            if (byte and 0x80 == 0) return value
        }
        error("varint too long")
    }

    private companion object {
        // A port nothing listens on: the suite's proxy and backends use 25781 to 25783.
        const val DOWN_PORT = 25789

        // Any version answers a status request; this one is 1.21.4's.
        const val STATUS_PROTOCOL = 769
    }
}
