@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.connection

import com.google.gson.JsonParser
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Location
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerKickEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.server.ServerListPingEvent
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.connection.CookieCodec
import studio.sculk.connection.CookieKey
import studio.sculk.connection.CookieSigner
import studio.sculk.connection.Favicon
import studio.sculk.connection.LinkType
import studio.sculk.connection.LoginDecision
import studio.sculk.connection.Motd
import studio.sculk.connection.OnFailure
import studio.sculk.connection.PingResponse
import studio.sculk.connection.PreloadKey
import studio.sculk.connection.ServerLinks
import studio.sculk.connection.StepPhase
import studio.sculk.connection.StepResult
import studio.sculk.connection.TransferTarget
import studio.sculk.connection.encodeChecked
import studio.sculk.connection.paper.PaperConnections
import studio.sculk.event.observe
import studio.sculk.getOrThrow
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.awaitValue
import studio.sculk.itest.harness.kickedWith
import studio.sculk.paper.SculkPaperPlugin
import studio.sculk.playerdata.PlayerData
import studio.sculk.playerdata.PlayerDataSettings
import studio.sculk.playerdata.paper.open
import studio.sculk.playerdata.paper.update
import studio.sculk.playerdata.testing.FakePlayerStore
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.imageio.ImageIO
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Drives real clients through every connection-level API: login gates and preloads, configuration
 * steps, cookies (signed, forged and read at login), server links, transfers, the spawn hook and a
 * raw server-list ping. On 1.21.4 it asserts the documented degradations instead: no cookies at login
 * and steps right after join. Writes `results.properties` and stops the server.
 */
class ConnectionCheckPlugin : SculkPaperPlugin(), Listener {
    private val results = Scenarios(passDetail = true)
    private val plain = PlainTextComponentSerializer.plainText()
    private lateinit var connections: PaperConnections
    private lateinit var token: CookieKey<String>
    private lateinit var visit: CookieKey<String>

    private val stepsRan = ConcurrentHashMap<String, MutableList<String>>()
    private val joined = ConcurrentHashMap.newKeySet<String>()
    private val loginCookies = ConcurrentHashMap<String, String>()
    private val kicks = ConcurrentHashMap<String, String>()
    private val slowStarted = AtomicLong()
    private val released = CopyOnWriteArrayList<String>()
    private val twice = AtomicInteger()
    private val pings = CopyOnWriteArrayList<String>()
    private val spawnChosen = ConcurrentHashMap<String, Location>()
    private val visits = FakePlayerStore<String>()
    private val adopted = FakePlayerStore<String>()
    private val quitUpdates = ConcurrentHashMap<String, String>()
    private val profile = PreloadKey<String>("profile") { released += it }

    override suspend fun start() {
        connections = PaperConnections(sculk)
        val signer = CookieSigner.of(Secret("connection-check-secret-".repeat(2))).getOrThrow()
        token = connections.cookieKey("token", signer.signed(CookieCodec.utf8, 10.minutes))
        visit = connections.cookieKey("visit", signer.signed(CookieCodec.utf8, 10.minutes))

        connections.login.preload(profile, timeout = SLOW_TIMEOUT) { attempt ->
            if (attempt.name == "SlowBot") {
                slowStarted.set(System.nanoTime())
                // A blocking driver call: the timeout must end the wait without interrupting it.
                Thread.sleep(SLOW_LOAD_MILLIS)
            }
            if (attempt.name == "TwiceBot") "login ${twice.incrementAndGet()} of TwiceBot" else "profile of ${attempt.name}"
        }
        val returning = PreloadKey<String>("returning")
        connections.login.preload(returning, onFailure = OnFailure.Allow) { attempt ->
            val read = attempt.readCookie(visit)
            loginCookies[attempt.name] = describe(read)
            (read as? SculkResult.Success)?.value ?: "first visit"
        }
        connections.login.gate("allow-list") { attempt ->
            if (attempt.name == "DeniedBot") LoginDecision.Deny(Component.text("You are not on the list")) else LoginDecision.Allow
        }
        connections.login.gate("forged-visit") { attempt ->
            val read = loginCookies[attempt.name].orEmpty()
            if (read.startsWith("InvalidInput")) LoginDecision.Deny(Component.text("Forged cookie")) else LoginDecision.Allow
        }

        connections.steps.step("terms", order = 10) { player ->
            record(player.name, "terms")
            if (player.name == "StepKickBot") StepResult.Disconnect(Component.text("Rules declined")) else StepResult.Continue
        }
        connections.steps.step("profile", order = 0) { player ->
            record(player.name, "profile")
            if (player.name == "CookieBot") player.storeCookie(token, "rank=vip").getOrThrow()
            StepResult.Continue
        }

        connections.links.global(
            ServerLinks.builder()
                .link(LinkType.WEBSITE, "https://sculk.studio")
                .link(Component.text("Discord"), "https://discord.gg/sculk")
                .build().getOrThrow(),
        )

        val favicon = Favicon.png(icon()).getOrThrow()
        val motd = Motd()
        connections.ping { request ->
            pings += "${request.virtualHost}|${request.protocolVersion}"
            PingResponse(
                description = motd.render(listOf("<gold>Sculk <name>", "<gray>Welcome"), mapOf("name" to "<red>evil</red>"), centred = true),
                maxPlayers = 2026,
                sample = listOf("Sculk sample"),
                favicon = favicon,
                contact = CONTACT,
            )
        }

        connections.spawnLocation { request ->
            if (request.name != "SpawnBot") return@spawnLocation null
            request.proposed.clone().add(3.0, 0.0, 3.0).also { spawnChosen[request.name] = it }
        }

        openVisits("visits", visits)

        server.pluginManager.registerEvents(this, this)
        server.globalRegionScheduler.runDelayed(this, { thread(name = "connection-check") { check() } }, 20)
    }

    private suspend fun openVisits(name: String, store: FakePlayerStore<String>) {
        val playerData = PlayerData.open(sculk.scope, PlayerDataSettings(name), store, sculk) { "never quit" }.getOrThrow()
        // After the open, so at the same priority this runs after the handler that lets go of the profile.
        sculk.events.observe<PlayerQuitEvent> { event ->
            quitUpdates["$name of ${event.player.name}"] = runCatching { playerData.update(event.player) { "quit" } }.toString()
        }
    }

    private fun record(name: String, step: String) {
        stepsRan.computeIfAbsent(name) { CopyOnWriteArrayList() } += "$step${if (name in joined) "@joined" else "@configuring"}"
    }

    private fun describe(read: SculkResult<String?>): String = when (read) {
        is SculkResult.Success -> "Success(${read.value})"
        is SculkFailure -> "${read::class.simpleName}: ${read.describe()}"
    }

    @EventHandler(priority = EventPriority.LOWEST)
    fun onJoin(event: PlayerJoinEvent) {
        joined += event.player.name
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onKick(event: PlayerKickEvent) {
        kicks[event.player.name] = plain.serialize(event.reason())
    }

    private fun icon(): ByteArray {
        val image = BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB)
        for (x in 0 until 64) image.setRGB(x, x, 0xFF33AA99.toInt())
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    private fun check() {
        try {
            Checks().run()
        } catch (failure: Throwable) {
            results.putIfAbsent("a-denied-login-gets-the-gate-message", "FAIL: ${failure::class.simpleName}: ${failure.message}")
        }
        dataFolder.mkdirs()
        results.write(File(dataFolder, "results.properties"))
        server.globalRegionScheduler.run(this) { server.shutdown() }
    }

    private inner class Checks {
        private val configurable = !server.minecraftVersion.startsWith("1.21.4")

        fun run() {
            section("a-raw-status-ping-gets-the-rendered-motd", ::ping)
            section("a-denied-login-gets-the-gate-message", ::gates)
            section("of-two-logins-of-one-player-the-one-that-ends-releases-only-its-own-data", ::secondLogin)
            section("a-slow-preload-times-out-on-time-and-releases-its-late-value", ::slowPreload)
            section("steps-run-in-order-in-the-phase-the-server-has", ::steps)
            section("a-signed-cookie-round-trips-through-the-client", ::cookies)
            section("login-cookies-follow-the-api", ::loginCookie)
            section("server-links-reach-the-client", ::linksAndTransfer)
            section("the-spawn-hook-places-the-player", ::spawn)
            section("a-quit-observer-can-change-the-profile-and-it-is-saved", ::quit)
        }

        // A section that throws outside a verdict fails its first check and lets the next section run.
        private fun section(key: String, body: () -> Unit) {
            try {
                body()
            } catch (failure: Throwable) {
                results.putIfAbsent(key, "FAIL: ${failure::class.simpleName}: ${failure.message}")
            }
        }

        private fun ping() {
            results.verdict("a-raw-status-ping-gets-the-rendered-motd") {
                val json = JsonParser.parseString(statusPing("motd.sculk.test")).asJsonObject
                val description = plain.serialize(GsonComponentSerializer.gson().deserializeFromTree(json.get("description")))
                val lines = description.split('\n')
                val players = json.getAsJsonObject("players")
                val sample = players.getAsJsonArray("sample")?.map { it.asJsonObject.get("name").asString }
                val ok = lines.size == 2 && lines[0].trim() == "Sculk <red>evil</red>" && lines[0].startsWith(" ") &&
                    players.get("max").asInt == 2026 && sample == listOf("Sculk sample") &&
                    json.get("favicon").asString.startsWith("data:image/png;base64,") && pings.any { it.startsWith("motd.sculk.test") }
                ok to "description '$description', max ${players.get("max")}, sample $sample, handler saw $pings"
            }
            // Paper 26.4 added the contact to ServerListPingEvent; older servers have nowhere to put it.
            results.verdict("the-ping-contact-is-sent-where-the-server-has-one") {
                val json = statusPing("motd.sculk.test")
                val supported = ServerListPingEvent::class.java.methods.any { it.name == "setContact" }
                (CONTACT in json == supported) to "setContact on this server $supported, status $json".take(400)
            }
        }

        private fun gates() {
            BotDriver("DeniedBot", server.port).use { bot ->
                results.verdict("a-denied-login-gets-the-gate-message") {
                    val gone = bot.await("DISCONNECTED", 30)
                    (gone.fields[0] == "You are not on the list" && server.getPlayerExact("DeniedBot") == null) to "disconnected: ${gone.fields}"
                }
            }
            BotDriver("AllowBot", server.port).use { bot ->
                bot.await("JOINED", 60)
                val id = awaitPlayer("AllowBot")
                results.verdict("an-allowed-login-joins-with-its-preloaded-data") {
                    val loaded = connections.login.preloaded(id, profile)
                    (loaded == "profile of AllowBot") to "preloaded '$loaded'"
                }
                results.verdict("client-information-is-reported") {
                    val info = awaitValue(10.seconds, 250.milliseconds) { connections.clients.info(id) }
                    (info != null && info.viewDistance > 0) to "info $info"
                }
            }
        }

        // Both logins pass the gates. A full server then refuses the second one, or drops the older session first and so makes
        // room, as 1.21.4 and Canvas do. Folia drops the older one and still refuses the second. Whoever is online keeps theirs.
        private fun secondLogin() {
            BotDriver("TwiceBot", server.port).use { first ->
                first.await("JOINED", 60)
                val id = awaitPlayer("TwiceBot")
                val older = server.getPlayer(id)
                val room = server.maxPlayers
                server.maxPlayers = server.onlinePlayers.size
                try {
                    BotDriver("TwiceBot", server.port).use {
                        results.verdict("of-two-logins-of-one-player-the-one-that-ends-releases-only-its-own-data") {
                            // By identity: two sessions of one player are equal.
                            fun expected(): Pair<List<String>, String?> {
                                val online = server.getPlayer(id)
                                return when {
                                    online == null -> listOf("login 1 of TwiceBot", "login 2 of TwiceBot") to null
                                    online === older -> listOf("login 2 of TwiceBot") to "login 1 of TwiceBot"
                                    else -> listOf("login 1 of TwiceBot") to "login 2 of TwiceBot"
                                }
                            }
                            fun found() = ofTwiceBot().sorted() to connections.login.preloaded(id, profile)
                            val settled = awaitValue(20.seconds, 250.milliseconds) { true.takeIf { twice.get() == 2 && found() == expected() } }
                            // Long enough for a late close event of either connection to release the wrong one.
                            Thread.sleep(SETTLE_MILLIS)
                            (settled == true && found() == expected()) to "released and kept ${found()}, expected ${expected()}"
                        }
                    }
                } finally {
                    server.maxPlayers = room
                }
            }
            results.verdict("a-player-who-leaves-releases-their-data") {
                val gone = awaitValue(10.seconds, 250.milliseconds) { true.takeIf { ofTwiceBot().size == 2 } }
                (gone == true) to "released ${ofTwiceBot()}"
            }
        }

        private fun ofTwiceBot(): List<String> = released.filter { it.endsWith("TwiceBot") }

        private fun slowPreload() {
            BotDriver("SlowBot", server.port).use { bot ->
                results.verdict("a-slow-preload-times-out-on-time-and-releases-its-late-value") {
                    val gone = bot.await("DISCONNECTED", 30)
                    val waitedMillis = (System.nanoTime() - slowStarted.get()) / 1_000_000
                    Thread.sleep(SLOW_LOAD_MILLIS + 1_000)
                    val ok = gone.fields[0] == OnFailure.DEFAULT_REASON.let(plain::serialize) &&
                        waitedMillis < SLOW_LOAD_MILLIS && released.count { it == "profile of SlowBot" } == 1
                    ok to "disconnected after about $waitedMillis ms with ${gone.fields}; released $released"
                }
            }
        }

        private fun steps() {
            BotDriver("StepBot", server.port).use { bot ->
                bot.await("JOINED", 60)
                awaitPlayer("StepBot")
                results.verdict("steps-run-in-order-in-the-phase-the-server-has") {
                    val ran = awaitValue(10.seconds, 250.milliseconds) { stepsRan["StepBot"]?.takeIf { it.size == 2 } }?.toList()
                    val phase = if (configurable) StepPhase.CONFIGURATION else StepPhase.JOIN
                    val where = if (configurable) "configuring" else "joined"
                    val ok = connections.steps.phase == phase && ran == listOf("profile@$where", "terms@$where")
                    ok to "phase ${connections.steps.phase} on ${server.minecraftVersion}, ran $ran"
                }
            }
            BotDriver("StepKickBot", server.port).use { bot ->
                results.verdict("a-step-can-turn-a-player-away") {
                    val gone = bot.await("DISCONNECTED", 60)
                    // On the join path the step kicks a player in the world; the configuration path refuses the connection.
                    val serverReason = if (configurable) null else awaitValue(5.seconds, 100.milliseconds) { kicks["StepKickBot"] }
                    kickedWith("Rules declined", gone.fields[0], serverReason)
                }
            }
        }

        private fun cookies() {
            BotDriver("CookieBot", server.port).use { bot ->
                // On 1.21.4 the step that stores the cookie runs after join, so the order of the two events varies.
                val id = awaitPlayer("CookieBot")
                val stored = bot.await("COOKIESTORE", 60) { it.fields[0] == token.asString }
                results.verdict("a-signed-cookie-round-trips-through-the-client") {
                    val read = suspended { connections.cookies.read(id, token) }
                    (read == SculkResult.success("rank=vip")) to "stored ${stored.fields[1].length / 2} bytes, read ${describe(read)}"
                }
                results.verdict("a-forged-or-tampered-cookie-is-refused") {
                    bot.setCookie(token.asString, "rank=admin".toByteArray())
                    val forged = suspended { connections.cookies.read(id, token) }
                    val tampered = java.util.HexFormat.of().parseHex(stored.fields[1]).also { it[9] = (it[9] + 1).toByte() }
                    bot.setCookie(token.asString, tampered)
                    val changed = suspended { connections.cookies.read(id, token) }
                    (forged is SculkFailure.InvalidInput && changed is SculkFailure.InvalidInput) to
                        "forged: ${describe(forged)}; tampered: ${describe(changed)}"
                }
            }
        }

        private fun loginCookie() {
            val signed = visit.encodeChecked("returning player").getOrThrow()
            BotDriver("ReturnBot", server.port, cookies = mapOf(visit.asString to signed)).use { bot ->
                bot.await("JOINED", 60)
                awaitPlayer("ReturnBot")
                results.verdict("login-cookies-follow-the-api") {
                    val read = loginCookies["ReturnBot"].orEmpty()
                    val ok = if (configurable) {
                        connections.readsCookiesAtLogin && read == "Success(returning player)"
                    } else {
                        !connections.readsCookiesAtLogin && read.startsWith("UnsupportedCapability")
                    }
                    ok to "${server.minecraftVersion}: reads at login ${connections.readsCookiesAtLogin}, read $read"
                }
            }
            if (configurable) {
                BotDriver("ForgedBot", server.port, cookies = mapOf(visit.asString to "returning player".toByteArray())).use { bot ->
                    results.verdict("a-forged-login-cookie-is-refused-at-the-gate") {
                        val gone = bot.await("DISCONNECTED", 30)
                        (gone.fields[0] == "Forged cookie") to "disconnected: ${gone.fields}; read ${loginCookies["ForgedBot"]}"
                    }
                }
            } else {
                results["a-forged-login-cookie-is-refused-at-the-gate"] = "PASS: Paper ${server.minecraftVersion} reads no cookies at login"
            }
        }

        private fun linksAndTransfer() {
            BotDriver("LinkBot", server.port).use { bot ->
                val links = bot.await("LINKS", 60)
                bot.await("JOINED", 60)
                val id = awaitPlayer("LinkBot")
                results.verdict("server-links-reach-the-client") {
                    val sent = links.fields[0].split('|')
                    val ok = sent.size == 2 && sent[0].endsWith("=https://sculk.studio") && sent[1] == "Discord=https://discord.gg/sculk"
                    ok to "links $sent"
                }
                results.verdict("a-transfer-sends-the-validated-host-and-port") {
                    val refused = TransferTarget.of("evil host/path", 25570)
                    val target = TransferTarget.of("play.example.net", 25570).getOrThrow()
                    val sent = connections.transfers.transfer(id, target)
                    val packet = bot.await("TRANSFER", 30)
                    val ok = refused is SculkFailure.InvalidInput && sent == SculkResult.ok() && packet.fields == listOf("play.example.net", "25570")
                    ok to "packet ${packet.fields}, bad host ${refused::class.simpleName}"
                }
            }
        }

        private fun spawn() {
            BotDriver("SpawnBot", server.port).use { bot ->
                bot.await("JOINED", 60)
                val id = awaitPlayer("SpawnBot")
                results.verdict("the-spawn-hook-places-the-player") {
                    val chosen = spawnChosen["SpawnBot"]
                    val at = onEntity(id) { it.location }
                    val ok = chosen != null && at != null && at.x == chosen.x && at.z == chosen.z
                    ok to "chosen $chosen, at $at (while configuring ${connections.spawnsWhileConfiguring})"
                }
            }
        }

        private fun quit() {
            val id = BotDriver("QuitBot", server.port).use { bot ->
                bot.await("JOINED", 60)
                // As after a reload: this player is online already, so no login of theirs holds the profile as well.
                awaitPlayer("QuitBot").also { suspended { openVisits("adopted", adopted) } }
            }
            results.verdict("a-quit-observer-can-change-the-profile-and-it-is-saved") {
                // Well before the first autosave, five minutes in: only the quit itself can have saved it.
                val stored = awaitValue(20.seconds, 100.milliseconds) {
                    listOf(visits.all[id], adopted.all[id]).takeIf { null !in it }
                } ?: listOf(visits.all[id], adopted.all[id])
                (stored == listOf("quit", "quit")) to "stored $stored for a login and an adopted player, updates: " +
                    quitUpdates.filterKeys { it.endsWith("QuitBot") }
            }
        }

        private fun statusPing(host: String): String = Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", server.port), 5_000)
            socket.soTimeout = 10_000
            val handshake = ByteArrayOutputStream().apply {
                varInt(0x00)
                varInt(STATUS_PROTOCOL)
                val bytes = host.toByteArray()
                varInt(bytes.size)
                write(bytes)
                write(server.port shr 8)
                write(server.port and 0xFF)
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

        private fun <T> suspended(block: suspend () -> T): T {
            val done = CompletableFuture<T>()
            sculk.scope.launch { done.complete(block()) }
            return done.get(30, TimeUnit.SECONDS)
        }

        private fun <T> onEntity(id: UUID, block: (org.bukkit.entity.Player) -> T): T? {
            val player = server.getPlayer(id) ?: return null
            val done = CompletableFuture<T>()
            player.scheduler.run(this@ConnectionCheckPlugin, { done.complete(block(player)) }, { done.complete(null) })
            return done.get(10, TimeUnit.SECONDS)
        }

        private fun awaitPlayer(name: String): UUID =
            checkNotNull(awaitValue(20.seconds, 250.milliseconds) { server.getPlayerExact(name)?.uniqueId }) { "$name never joined" }

    }

    private companion object {
        const val CONTACT = "ops@sculk.test"
        val SLOW_TIMEOUT = 2.seconds
        const val SLOW_LOAD_MILLIS = 6_000L
        const val SETTLE_MILLIS = 1_000L

        // Any version answers a status request; this one is 1.21.4's.
        const val STATUS_PROTOCOL = 769
    }
}
