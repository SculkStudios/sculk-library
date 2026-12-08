package studio.sculk.itest.velocity

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.delayTicks
import studio.sculk.execution.withAsync
import studio.sculk.getOrThrow
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.harness.passIf
import studio.sculk.network.MessageType
import studio.sculk.network.Network
import studio.sculk.network.NetworkFailure
import studio.sculk.network.NetworkSettings
import studio.sculk.network.NodeIdentity
import studio.sculk.network.PluginMessagingTransport
import studio.sculk.network.RequestType
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

// The wire format the backend plugin declares too: the two plugins share types by shape, not by class.
@Serializable
data class EchoRequest(val text: String)

@Serializable
data class EchoReply(val text: String, val players: List<String>)

@Serializable
data class Probe(val nonce: Int)

@Serializable
data class ProbeResult(val nonce: Int, val total: Int, val ranOnGlobal: Boolean)

@Serializable
data class SumRequest(val a: Int, val b: Int)

@Serializable
data class SumReply(val total: Int)

@Serializable
data class StatsQuery(val detail: Boolean = false)

@Serializable
data class StatsReply(val received: Long, val rejectedAuthentication: Long, val malformed: Long)

val ECHO = RequestType("sculktest:echo", EchoRequest.serializer(), EchoReply.serializer())
val SUM = RequestType("sculktest:sum", SumRequest.serializer(), SumReply.serializer())
val STATS = RequestType("sculktest:stats", StatsQuery.serializer(), StatsReply.serializer())
val PROBE = MessageType("sculktest:probe", Probe.serializer())
val PROBE_RESULT = MessageType("sculktest:probe-result", ProbeResult.serializer())

/**
 * The proxy and a real Paper backend talking over plugin messaging, configured as the networking
 * guide recommends: a network secret of its own, never the forwarding secret, and an Ed25519
 * identity per node. The suite starts Paper behind this proxy, proves nothing travels without a player, joins the test client so its connection
 * carries the frames, then sends typed messages and requests both ways and has the client forge a
 * frame on the network's channel, which must reach neither the proxy's handlers nor the backend.
 * The proxy pack scenarios follow while the network is open, since the backend offers its pack on request.
 */
internal class NetworkScenarios(private val plugin: VelocityThreadingPlugin) {
    private val proxy get() = plugin.proxyServer

    suspend fun run() {
        val paperDir = System.getProperty("sculk.itest.paper.dir")
        if (paperDir == null) {
            plugin.scenario("network-paper-backend") { "SKIP: the proxy was started without a Paper backend" }
            return
        }
        val proxyKeys = NodeIdentity.generate()
        val lobbyKeys = NodeIdentity.generate()
        // The lobby's private key reaches its process in a file, never on a command line.
        val lobbyKeyFile = File("lobby.key").apply { writeText(lobbyKeys.privateKey.reveal()) }
        val lobbyIdentity = listOf(
            "-Dsculk.itest.network.keyFile=${lobbyKeyFile.absolutePath}",
            "-Dsculk.itest.network.proxyKey=${proxyKeys.publicKey}",
        )
        val backend = withAsync { PaperBackend(File(paperDir), extraArguments = lobbyIdentity) }
        // The second backend, only a destination for server switches, starts beside the first.
        val hub = System.getProperty("sculk.itest.hub.dir")?.let { withAsync { PaperBackend(File(it), heap = "768M") } }
        try {
            scenarios(NodeIdentity(proxyKeys.privateKey, mapOf("lobby" to lobbyKeys.publicKey)))
        } finally {
            withAsync {
                backend.stop()
                hub?.stop()
            }
        }
    }

    private suspend fun scenarios(identity: NodeIdentity) {
        val secret = Secret(Files.readString(Path.of("network.secret")).trim())
        val settings = NetworkSettings(Network.PROXY, secret, identity = identity)
        val network = Network.open(plugin.sculk.scope, settings, PluginMessagingTransport(plugin.sculk.messaging), plugin.sculk.log).getOrThrow()
        network.respond(SUM, ExecutionContext.Async) { _, request -> SculkResult.success(SumReply(request.a + request.b)) }

        plugin.scenario("network-backend-starts-behind-the-proxy", timeout = 300.seconds) {
            val lobby = proxy.getServer("lobby").orElseThrow()
            var reachable = false
            var waited = 0
            while (!reachable && waited++ < 240) {
                reachable = withTimeoutOrNull(5.seconds) { runCatching { lobby.ping().await() }.isSuccess } ?: false
                if (!reachable) delayTicks(20)
            }
            passIf(reachable) { "lobby did not answer a ping within four minutes" }
        }
        plugin.scenario("network-without-a-player-has-no-carrier") {
            val carrier = network.carrier("lobby")
            val sent = network.send("lobby", PROBE, Probe(0))
            passIf(!carrier.isAvailable && sent is NetworkFailure.NoCarrier) { "carrier $carrier, send $sent" }
        }
        try {
            messaging(network)
            ProxyPackScenarios(plugin).run(network)
            ProxyConnectionScenarios(plugin, plugin.connections).run()
        } finally {
            network.close()
        }
    }

    private suspend fun messaging(network: Network) {
        val probes = CompletableDeferred<ProbeResult>()
        network.listen(PROBE_RESULT, ExecutionContext.Proxy) { _, result -> probes.complete(result) }
        val bot = withAsync { BotDriver("NetBot", proxy.boundAddress.port) }
        try {
            plugin.scenario("network-client-joins-the-backend", timeout = 120.seconds) {
                withAsync { bot.await("JOINED", 90) }
                var waited = 0
                while (!network.carrier("lobby").isAvailable && waited++ < 200) delayTicks(1)
                passIf(network.carrier("lobby").isAvailable) { "carrier ${network.carrier("lobby")}" }
            }
            plugin.scenario("network-request-crosses-plugin-messaging") {
                val reply = network.request("lobby", ECHO, EchoRequest("hello"), timeout = 10.seconds)
                passIf(reply == SculkResult.success(EchoReply("hello, from lobby to proxy", listOf("NetBot")))) { "reply $reply" }
            }
            plugin.scenario("network-messages-and-requests-cross-both-ways") {
                val sent = network.send("lobby", PROBE, Probe(41))
                val result = withTimeoutOrNull(15.seconds) { probes.await() }
                passIf(sent == SculkResult.ok() && result == ProbeResult(41, 42, ranOnGlobal = true)) { "sent $sent, probe result $result" }
            }
            plugin.scenario("network-client-frames-reach-no-handler") {
                val before = network.stats()
                withAsync { bot.pluginMessage(PluginMessagingTransport.DEFAULT_CHANNEL, forgedFrame()) }
                delayTicks(20)
                val after = network.stats()
                val backend = network.request("lobby", STATS, StatsQuery(), timeout = 10.seconds).getOrThrow()
                passIf(after.received == before.received && after.rejectedAuthentication == 0L && backend.rejectedAuthentication == 0L) {
                    "proxy before $before after $after, backend $backend"
                }
            }
        } finally {
            withAsync { bot.close() }
        }
    }

    /** A frame with a valid header and a made-up signature: what a client without the secret can send. */
    private fun forgedFrame(): ByteArray = byteArrayOf('S'.code.toByte(), 'K'.code.toByte(), 1) + ByteArray(120) { (it * 7).toByte() }

    /**
     * Paper, started as its own process in [directory], which the build prepared with this proxy's
     * forwarding secret; the network secret and [extraArguments] reach the network backend plugin.
     */
    private class PaperBackend(private val directory: File, heap: String = "1G", extraArguments: List<String> = emptyList()) {
        private val process: Process = ProcessBuilder(
            listOf(
                ProcessHandle.current().info().command().orElse("java"),
                "-Xmx$heap",
                "-Dcom.mojang.eula.agree=true",
                "-Dsculk.itest.network.secretFile=${File("network.secret").absolutePath}",
            ) + extraArguments + listOf(
                "-jar",
                requireNotNull(System.getProperty("sculk.itest.paper.jar")) { "sculk.itest.paper.jar is not set" },
                "--nogui",
            ),
        ).directory(directory).redirectErrorStream(true).redirectOutput(File(directory, "console.log")).start()

        fun stop() {
            runCatching {
                process.outputStream.bufferedWriter().apply {
                    write("stop\n")
                    flush()
                }
            }
            if (!process.waitFor(90, TimeUnit.SECONDS)) process.destroyForcibly().waitFor(10, TimeUnit.SECONDS)
        }
    }
}
