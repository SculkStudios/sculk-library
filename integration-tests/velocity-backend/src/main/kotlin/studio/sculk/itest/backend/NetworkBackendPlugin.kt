package studio.sculk.itest.backend

import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import org.bukkit.Bukkit
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.withGlobal
import studio.sculk.getOrNull
import studio.sculk.getOrThrow
import studio.sculk.network.MessageType
import studio.sculk.network.Network
import studio.sculk.network.NetworkSettings
import studio.sculk.network.PluginMessagingTransport
import studio.sculk.network.RequestType
import studio.sculk.paper.SculkPaperPlugin
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

// The wire format the proxy suite declares too: the two plugins share types by shape, not by class.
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
 * Joins the network as `lobby` over plugin messaging, behind the proxy suite. It answers the proxy's
 * requests and, sent a probe, asks the proxy a question of its own and reports the answer, so
 * messages and requests cross in both directions on the real carrier: the test client's connection.
 */
class NetworkBackendPlugin : SculkPaperPlugin() {
    override suspend fun start() {
        val secret = Secret(Files.readString(Path.of(System.getProperty("sculk.itest.network.secretFile"))).trim())
        val network = Network.open(sculk, PluginMessagingTransport(sculk.messaging), NetworkSettings("lobby", secret)).getOrThrow()
        network.respond(ECHO, ExecutionContext.Async) { from, request ->
            SculkResult.success(EchoReply("${request.text}, from lobby to $from", Bukkit.getOnlinePlayers().map { it.name }.sorted()))
        }
        network.respond(STATS, ExecutionContext.Async) { _, _ ->
            val stats = network.stats()
            SculkResult.success(StatsReply(stats.received, stats.rejectedAuthentication, stats.malformed))
        }
        network.listen(PROBE, ExecutionContext.Global) { from, probe ->
            val onGlobal = Bukkit.isGlobalTickThread()
            val total = network.request(from, SUM, SumRequest(probe.nonce, 1)).getOrNull()?.total ?: -1
            network.send(from, PROBE_RESULT, ProbeResult(probe.nonce, total, onGlobal))
        }
        // A backend whose proxy died without stopping it stops itself.
        sculk.scope.launch {
            delay(6.minutes)
            withGlobal { Bukkit.shutdown() }
        }
    }
}
