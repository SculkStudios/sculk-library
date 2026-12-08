package studio.sculk.itest.velocity

import com.sun.net.httpserver.HttpServer
import com.velocitypowered.api.event.player.ServerPostConnectEvent
import com.velocitypowered.api.proxy.Player
import com.velocitypowered.api.proxy.player.ResourcePackInfo
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import studio.sculk.event.EventPriority
import studio.sculk.execution.delayTicks
import studio.sculk.execution.withAsync
import studio.sculk.getOrNull
import studio.sculk.itest.bot.BotDriver
import studio.sculk.network.Network
import studio.sculk.network.RequestType
import studio.sculk.resourcepack.PackAttempt
import studio.sculk.resourcepack.PackDescriptor
import studio.sculk.resourcepack.PackIds
import studio.sculk.resourcepack.PackStack
import studio.sculk.resourcepack.PackState
import studio.sculk.resourcepack.Sha1
import studio.sculk.resourcepack.velocity.VelocityPacks
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.time.Duration.Companion.seconds

// The wire format the backend plugin declares too: the proxy asks the backend to offer its own pack.
@Serializable
data class PushPack(val player: String, val id: String, val url: String, val sha1: String)

@Serializable
data class PushReply(val status: String)

val PUSH_PACK = RequestType("sculktest:push-pack", PushPack.serializer(), PushReply.serializer())

/**
 * `VelocityPacks` on the real proxy with the real client: a required proxy pack offered when the
 * player first reaches a backend and followed to LOADED, a backend pack beside it with no id clash,
 * a backend's id refused, the proxy pack kept across a switch to a second backend and not re-sent
 * when offered again, removal of a loaded and of a pending pack, and a declined pack that kicks when
 * required and lets the player stay when not. Packs are served by a plain HTTP server in this proxy.
 */
internal class ProxyPackScenarios(private val plugin: VelocityThreadingPlugin) {
    private val proxy get() = plugin.proxyServer
    private val joinOffers = ConcurrentHashMap<String, PackDescriptor>()
    private val joinAttempts = ConcurrentHashMap<String, PackAttempt>()

    suspend fun run(network: Network) {
        val bytes = mapOf(
            "proxy" to zip("Sculk proxy pack"),
            "optional" to zip("Sculk optional proxy pack"),
            "extra" to zip("Sculk extra proxy pack"),
            "backend" to zip("Sculk backend pack"),
        )
        val server = withAsync { PackServer(bytes) }
        val scope = plugin.sculk.scope.child("proxy-packs")
        try {
            val packs = VelocityPacks(plugin.sculk, scope)
            scope.resources.own(
                plugin.sculk.events.listen(ServerPostConnectEvent::class, EventPriority.NORMAL, false) { event ->
                    if (event.previousServer == null) {
                        joinOffers[event.player.username]?.let { joinAttempts[event.player.username] = packs.stack(event.player).offer(it) }
                    }
                },
            )
            fun descriptor(name: String, required: Boolean, prompt: String?, id: UUID = PackIds.proxy(OWNER, name)) =
                PackDescriptor(id, server.url(name), Sha1.of(bytes.getValue(name)), prompt, required)
            val required = descriptor("proxy", required = true, prompt = "<gold>The network pack, <player>")
            val optional = descriptor("optional", required = false, prompt = null)
            val backend = descriptor("backend", required = false, prompt = null, id = PackIds.server("SculkNetworkBackend", "ui"))
            Loaded(packs, network, required, backend, descriptor("extra", required = false, prompt = null)).run()
            declined(required, optional)
        } finally {
            scope.close()
            withAsync { server.close() }
        }
    }

    /** One client that loads everything, from its first backend to the second. */
    private inner class Loaded(
        private val packs: VelocityPacks,
        private val network: Network,
        private val pack: PackDescriptor,
        private val backend: PackDescriptor,
        private val extra: PackDescriptor,
    ) {
        private lateinit var bot: BotDriver
        private lateinit var player: Player
        private lateinit var stack: PackStack
        private lateinit var attempt: PackAttempt

        suspend fun run() {
            joinOffers[NAME] = pack
            rateLimit()
            bot = withAsync { BotDriver(NAME, proxy.boundAddress.port, packs = "LOAD") }
            try {
                scenarios()
            } finally {
                withAsync { bot.close() }
            }
            plugin.scenario("packs-a-stack-ends-when-the-player-leaves") {
                var waited = 0
                while (proxy.getPlayer(NAME).isPresent && waited++ < 200) delayTicks(1)
                delayTicks(5)
                plugin.check(packs.stack(player.uniqueId) == null && !player.isActive) { "stack ${packs.stack(player.uniqueId)}, active ${player.isActive}" }
            }
        }

        private suspend fun scenarios() {
            plugin.scenario("packs-proxy-pack-loads-on-join", timeout = 120.seconds) {
                withAsync { bot.await("JOINED", 90) }
                val offered = withAsync { bot.await("PACK", 30) { it.fields[0] == pack.id.toString() } }
                val fetched = withAsync { bot.await("PACKFETCH", 30) { it.fields[0] == pack.id.toString() } }
                player = proxy.getPlayer(NAME).orElseThrow()
                attempt = checkNotNull(joinAttempts[NAME]) { "no attempt was offered on join" }
                stack = checkNotNull(packs.stack(player.uniqueId)) { "no stack for $NAME" }
                val state = attempt.await(20.seconds).getOrNull()
                val origin = awaitOrigin(pack.id)
                plugin.check(
                    state == PackState.LOADED && attempt.history.first() == PackState.OFFERED && offered.fields[3] == "true" &&
                        offered.fields[4] == "The network pack, $NAME" && offered.fields[2] == pack.sha1.hex && fetched.fields[1] == "200" &&
                        fetched.fields[3] == pack.sha1.hex && origin == ResourcePackInfo.Origin.PLUGIN_ON_PROXY && stack.attempt(pack.id) === attempt,
                ) { "state $state, history ${attempt.history}, offer ${offered.fields}, fetch ${fetched.fields}, Velocity origin $origin" }.let {
                    if (it == "PASS") "PASS: history ${attempt.history}" else it
                }
            }
            plugin.scenario("packs-backend-pack-coexists-with-the-proxy-pack", timeout = 60.seconds) {
                val push = PushPack(NAME, backend.id.toString(), backend.url.toString(), backend.sha1.hex)
                val reply = network.request("lobby", PUSH_PACK, push, timeout = 45.seconds).getOrNull()
                val loaded = withAsync { bot.await("PACKSTATUS", 30) { it.fields[0] == backend.id.toString() && it.fields[1] == "SUCCESSFULLY_LOADED" } }
                val origins = awaitOrigins(backend.id)
                plugin.check(
                    reply?.status == "SUCCESSFULLY_LOADED" && loaded.fields[1] == "SUCCESSFULLY_LOADED" &&
                        origins[backend.id] == ResourcePackInfo.Origin.DOWNSTREAM_SERVER && origins[pack.id] == ResourcePackInfo.Origin.PLUGIN_ON_PROXY &&
                        backend.id != pack.id && attempt.state == PackState.LOADED && stack.attempt(backend.id) == null && stack.attempts.size == 1 &&
                        withAsync { bot.count("PACKPOP") } == 0,
                ) { "backend saw ${reply?.status}, Velocity holds $origins, proxy attempt ${attempt.state}, stack ${stack.attempts}" }
            }
            plugin.scenario("packs-a-backend-id-is-refused-for-a-proxy-pack") {
                val clash = PackDescriptor(backend.id, pack.url, pack.sha1)
                val refused = runCatching { stack.offer(clash) }.exceptionOrNull()
                val sent = withAsync { bot.sees("PACK", 1_500) { it.fields[0] == backend.id.toString() } }
                plugin.check(refused is IllegalArgumentException && !sent && stack.attempts.size == 1) { "refused $refused, sent $sent, stack ${stack.attempts}" }
            }
            plugin.scenario("packs-proxy-pack-keeps-its-place-across-a-server-switch", timeout = 300.seconds) {
                val hub = proxy.getServer("hub").orElseThrow()
                check(awaitPing(hub)) { "hub did not answer a ping within four minutes" }
                val result = player.createConnectionRequest(hub).connect().await()
                withAsync { bot.await("JOINED", 60) }
                delayTicks(40)
                val origins = player.appliedResourcePacks.associate { it.id to it.originalOrigin }
                val popped = withAsync { bot.count("PACKPOP") { it.fields[0] == pack.id.toString() || it.fields[0].isEmpty() } } > 0
                val resent = withAsync { bot.count("PACK") { it.fields[0] == pack.id.toString() } } > 1
                val backendPopped = withAsync { bot.count("PACKPOP") { it.fields[0] == backend.id.toString() } } > 0
                val on = player.currentServer.map { it.serverInfo.name }.orElse("none")
                plugin.check(
                    result.isSuccessful && on == "hub" && !popped && !resent && origins[pack.id] == ResourcePackInfo.Origin.PLUGIN_ON_PROXY &&
                        attempt.state == PackState.LOADED && packs.stack(player.uniqueId) === stack,
                ) { "switch ${result.status}, on $on, proxy pack popped $popped, re-sent $resent, Velocity holds $origins, attempt ${attempt.state}" }.let {
                    // A finding, recorded either way: what the switch does to the first backend's pack.
                    if (it == "PASS") "PASS: on hub, Velocity holds $origins; the lobby's pack popped by the client: $backendPopped" else it
                }
            }
            plugin.scenario("packs-re-offering-a-loaded-proxy-pack-sends-nothing") {
                val again = runCatching { stack.offer(pack) }
                val sent = withAsync { bot.sees("PACK", 1_500) { it.fields[0] == pack.id.toString() } }
                plugin.check(again.getOrNull() === attempt && attempt.state == PackState.LOADED && !sent) {
                    "offer gave ${again.getOrNull() ?: again.exceptionOrNull()}, attempt ${attempt.state}, sent $sent"
                }
            }
            plugin.scenario("packs-removing-a-loaded-proxy-pack-pops-it") {
                val removed = stack.remove(pack.id)
                val popped = withAsync { bot.await("PACKPOP", 15) { it.fields[0] == pack.id.toString() } }
                delayTicks(5)
                val held = player.appliedResourcePacks.map { it.id }
                plugin.check(removed && popped.fields[0] == pack.id.toString() && pack.id !in held && attempt.state == PackState.LOADED) {
                    "removed $removed, Velocity holds $held, attempt ${attempt.history}"
                }
            }
            plugin.scenario("packs-removing-an-unanswered-proxy-pack-pops-it-once-answered") {
                // The client answers three seconds after the offer; Velocity can remove it only then.
                withAsync { bot.packMode("LATE") }
                val pending = stack.offer(extra)
                withAsync { bot.await("PACK", 15) { it.fields[0] == extra.id.toString() } }
                val removed = stack.remove(extra.id)
                val stateAtOnce = pending.state
                val early = withAsync { bot.sees("PACKPOP", 1_500) { it.fields[0] == extra.id.toString() } }
                val popped = withAsync { bot.await("PACKPOP", 15) { it.fields[0] == extra.id.toString() } }
                val answered = withAsync { bot.count("PACKSTATUS") { it.fields[0] == extra.id.toString() && it.fields[1] == "ACCEPTED" } }
                delayTicks(20)
                val held = player.appliedResourcePacks.map { it.id } + player.pendingResourcePacks.map { it.id }
                plugin.check(
                    removed && stateAtOnce == PackState.REMOVED && !early && answered == 1 && popped.fields[0] == extra.id.toString() &&
                        pending.history == listOf(PackState.OFFERED, PackState.REMOVED) && extra.id !in held && !stack.remove(UUID.randomUUID()),
                ) { "removed $removed, at once $stateAtOnce, popped before the answer $early, history ${pending.history}, Velocity holds $held" }
            }
        }

        private suspend fun awaitOrigin(id: UUID): ResourcePackInfo.Origin? = awaitOrigins(id)[id]

        // Velocity records a pack as applied on the network thread, around when the status event fires.
        private suspend fun awaitOrigins(id: UUID): Map<UUID, ResourcePackInfo.Origin> {
            var waited = 0
            while (player.appliedResourcePacks.none { it.id == id } && waited++ < 40) delayTicks(1)
            return player.appliedResourcePacks.associate { it.id to it.originalOrigin }
        }
    }

    private suspend fun declined(required: PackDescriptor, optional: PackDescriptor) {
        plugin.scenario("packs-a-declined-required-proxy-pack-kicks", timeout = 90.seconds) {
            joinOffers["DeclineBot"] = required
            rateLimit()
            val bot = withAsync { BotDriver("DeclineBot", proxy.boundAddress.port, packs = "DECLINE") }
            try {
                withAsync { bot.await("PACKSTATUS", 60) { it.fields[0] == required.id.toString() } }
                val gone = withAsync { bot.await("DISCONNECTED", 30) }
                val attempt = joinAttempts["DeclineBot"]
                val state = attempt?.await(10.seconds)?.getOrNull()
                plugin.check(state == PackState.DECLINED && attempt.history == listOf(PackState.OFFERED, PackState.DECLINED) && gone.fields.isNotEmpty()) {
                    "state $state, history ${attempt?.history}, kicked with '${gone.fields}'"
                }.let { if (it == "PASS") "PASS: kicked with '${gone.fields.first()}'" else it }
            } finally {
                withAsync { bot.close() }
            }
        }
        plugin.scenario("packs-a-declined-optional-proxy-pack-lets-the-player-stay", timeout = 90.seconds) {
            joinOffers["AllowBot"] = optional
            rateLimit()
            val bot = withAsync { BotDriver("AllowBot", proxy.boundAddress.port, packs = "DECLINE") }
            try {
                withAsync { bot.await("PACKSTATUS", 60) { it.fields[0] == optional.id.toString() } }
                val attempt = joinAttempts["AllowBot"]
                val state = attempt?.await(10.seconds)?.getOrNull()
                val kicked = withAsync { bot.sees("DISCONNECTED", 3_000) }
                val active = proxy.getPlayer("AllowBot").map { it.isActive }.orElse(false)
                plugin.check(state == PackState.DECLINED && !kicked && active) { "state $state, kicked $kicked, still online $active" }
            } finally {
                withAsync { bot.close() }
            }
        }
        plugin.scenario("packs-a-pending-proxy-pack-ends-disconnected-when-the-player-leaves", timeout = 90.seconds) {
            joinOffers["SilentBot"] = required
            rateLimit()
            val bot = withAsync { BotDriver("SilentBot", proxy.boundAddress.port, packs = "SILENT") }
            val offered = try {
                withAsync { bot.await("PACK", 60) { it.fields[0] == required.id.toString() } }
                joinAttempts["SilentBot"]?.state
            } finally {
                withAsync { bot.close() }
            }
            val state = joinAttempts["SilentBot"]?.await(15.seconds)?.getOrNull()
            plugin.check(offered == PackState.OFFERED && state == PackState.DISCONNECTED) { "while connected $offered, after leaving $state" }
        }
    }

    // Velocity refuses a second login from one address within its login-ratelimit of three seconds.
    private suspend fun rateLimit() = delayTicks(70)

    private suspend fun awaitPing(server: com.velocitypowered.api.proxy.server.RegisteredServer): Boolean {
        var waited = 0
        while (waited++ < 240) {
            if (withTimeoutOrNull(5.seconds) { runCatching { server.ping().await() }.isSuccess } == true) return true
            delayTicks(20)
        }
        return false
    }

    private fun zip(description: String): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("pack.mcmeta"))
            zip.write("""{"pack":{"pack_format":46,"description":"$description"}}""".toByteArray())
            zip.closeEntry()
        }
    }.toByteArray()

    /** Serves each pack at `/<name>.zip` on loopback, as any static host would. */
    private class PackServer(packs: Map<String, ByteArray>) : AutoCloseable {
        private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            packs.forEach { (name, bytes) ->
                createContext("/$name.zip") { exchange ->
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                }
            }
            start()
        }

        fun url(name: String): URI = URI.create("http://127.0.0.1:${server.address.port}/$name.zip")

        override fun close() = server.stop(0)
    }

    private companion object {
        const val OWNER = "sculk-threading"
        const val NAME = "PackBot"
    }
}
