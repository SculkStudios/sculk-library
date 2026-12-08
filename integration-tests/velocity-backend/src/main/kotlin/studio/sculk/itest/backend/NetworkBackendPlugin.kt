package studio.sculk.itest.backend

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import net.kyori.adventure.resource.ResourcePackInfo
import net.kyori.adventure.resource.ResourcePackRequest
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
import studio.sculk.network.NodeIdentity
import studio.sculk.network.PluginMessagingTransport
import studio.sculk.network.RequestType
import studio.sculk.paper.SculkPaperPlugin
import java.nio.file.Files
import java.net.URI
import java.nio.file.Path
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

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

@Serializable
data class PushPack(val player: String, val id: String, val url: String, val sha1: String)

@Serializable
data class PushReply(val status: String)

val PUSH_PACK = RequestType("sculktest:push-pack", PushPack.serializer(), PushReply.serializer())

/**
 * Joins the network as `lobby` over plugin messaging, behind the proxy suite. It answers the proxy's
 * requests and, sent a probe, asks the proxy a question of its own and reports the answer, so
 * messages and requests cross in both directions on the real carrier: the test client's connection.
 * Asked to, it offers a pack of its own, so the proxy suite can check its packs beside a backend's.
 */
class NetworkBackendPlugin : SculkPaperPlugin() {
    override suspend fun start() {
        val secret = Secret(Files.readString(Path.of(System.getProperty("sculk.itest.network.secretFile"))).trim())
        val identity = NodeIdentity(
            Secret(Files.readString(Path.of(System.getProperty("sculk.itest.network.keyFile"))).trim()),
            mapOf(Network.PROXY to System.getProperty("sculk.itest.network.proxyKey")),
        )
        val network = Network.open(sculk.scope, NetworkSettings("lobby", secret, identity = identity), PluginMessagingTransport(sculk.messaging), sculk.log)
            .getOrThrow()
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
        // The backend's own pack, offered beside the proxy's; the reply is the client's final answer.
        network.respond(PUSH_PACK, ExecutionContext.Async) { _, push ->
            val player = Bukkit.getPlayerExact(push.player) ?: return@respond SculkResult.success(PushReply("NO_PLAYER"))
            val answered = CompletableDeferred<String>()
            val request = ResourcePackRequest.resourcePackRequest()
                .packs(ResourcePackInfo.resourcePackInfo(UUID.fromString(push.id), URI.create(push.url), push.sha1))
                .replace(false)
                .required(false)
                .callback { _, status, _ -> if (!status.intermediate()) answered.complete(status.name) }
                .build()
            player.sendResourcePacks(request)
            SculkResult.success(PushReply(withTimeoutOrNull(30.seconds) { answered.await() } ?: "TIMED_OUT"))
        }
        // A backend whose proxy died without stopping it stops itself.
        sculk.scope.launch {
            delay(6.minutes)
            withGlobal { Bukkit.shutdown() }
        }
    }
}
