@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.resourcepacks

import studio.sculk.web.WebSettings
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerCommandPreprocessEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerKickEvent
import org.bukkit.event.player.PlayerResourcePackStatusEvent
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrNull
import studio.sculk.getOrThrow
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.harness.Scenarios
import studio.sculk.itest.harness.awaitValue
import studio.sculk.itest.harness.kickedWith
import studio.sculk.paper.SculkPaperPlugin
import studio.sculk.resourcepack.FontScanner
import studio.sculk.resourcepack.HostedPack
import studio.sculk.resourcepack.JoinPack
import studio.sculk.resourcepack.PackAttempt
import studio.sculk.resourcepack.PackDelivery
import studio.sculk.resourcepack.PackFiles
import studio.sculk.resourcepack.PackFormat
import studio.sculk.resourcepack.PackFormatRange
import studio.sculk.resourcepack.PackMeta
import studio.sculk.resourcepack.PackState
import studio.sculk.resourcepack.RequiredPackPolicy
import studio.sculk.resourcepack.ResourcePacks
import studio.sculk.resourcepack.Sha1
import studio.sculk.resourcepack.check
import studio.sculk.resourcepack.ktor.EmbeddedPackHost
import studio.sculk.resourcepack.ktor.PackHostSettings
import studio.sculk.resourcepack.model.Atlas
import studio.sculk.resourcepack.model.AtlasSource
import studio.sculk.resourcepack.model.BuiltPack
import studio.sculk.resourcepack.model.EquipmentModel
import studio.sculk.resourcepack.model.GlyphSpec
import studio.sculk.resourcepack.model.ItemModel
import studio.sculk.resourcepack.model.ItemModelDefinition
import studio.sculk.resourcepack.model.Language
import studio.sculk.resourcepack.model.ModelFile
import studio.sculk.resourcepack.model.PackBuilder
import studio.sculk.resourcepack.model.ResourceId
import studio.sculk.resourcepack.model.SelectCase
import studio.sculk.resourcepack.model.SelectProperty
import studio.sculk.resourcepack.model.Sound
import studio.sculk.resourcepack.model.SoundEvent
import studio.sculk.resourcepack.model.Tint
import studio.sculk.resourcepack.toPackFiles
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Serves a generated pack from the embedded host and sends it to real clients as a required join
 * pack: through the configuration phase where Paper has it (1.21.7 and later) and on join with a hold
 * where it does not. Checks the loaded path, a decline, a silent client and an in-game offer, and
 * records whether Bukkit's status event fires for packs answered while configuring. Writes
 * `results.properties` and stops the server.
 */
class ResourcePacksCheckPlugin : SculkPaperPlugin(), Listener {
    private val results = Scenarios(passDetail = true)
    private val statusEvents = CopyOnWriteArrayList<Pair<UUID, String>>()
    private val joinState = ConcurrentHashMap<String, PackState>()
    private val commands = ConcurrentHashMap<String, Boolean>()
    private val kicks = ConcurrentHashMap<String, String>()
    private lateinit var host: EmbeddedPackHost
    private lateinit var packs: ResourcePacks
    private lateinit var format: PackFormat
    private lateinit var joinPack: HostedPack
    private lateinit var extraPack: HostedPack
    private lateinit var packBytes: ByteArray
    private lateinit var built: BuiltPack
    private lateinit var builtFiles: PackFiles
    private lateinit var builtHosted: HostedPack

    override suspend fun start() {
        val scope = sculk.scope.child("resourcepacks-check")
        val hostPort = System.getProperty("sculk.itest.packHostPort").toInt()
        format = PackFormat.ofServer(server.javaClass.classLoader).getOrThrow()
        host = EmbeddedPackHost.open(scope, PackHostSettings(WebSettings(port = hostPort))).getOrThrow()
        packBytes = pack("Sculk join pack").toZip()
        joinPack = host.publish("join", packBytes).getOrThrow()
        extraPack = host.publish("extra", pack("Sculk extra pack").toZip()).getOrThrow()
        built = builtPack()
        builtFiles = built.toPackFiles(PackMeta("Sculk built pack", PackFormatRange(format)))
        builtHosted = host.publish("built", builtFiles.toZip()).getOrThrow()
        val kick = RequiredPackPolicy.Kick("<red>The Sculk pack is required, <player> (<state>)", timeout = KICK_TIMEOUT)
        packs = ResourcePacks(sculk, listOf(JoinPack(joinPack.descriptor(name, prompt = "<gold>Sculk needs this pack, <player>", required = true), kick)), scope)
        server.pluginManager.registerEvents(this, this)
        server.globalRegionScheduler.runDelayed(this, { thread(name = "resourcepacks-check") { check() } }, 20)
    }

    private fun pack(description: String): PackFiles = PackFiles.of(
        mapOf(
            "pack.mcmeta" to PackMeta(description, PackFormatRange(format)).toJson().toByteArray(),
            "assets/minecraft/font/default.json" to
                """{"providers":[{"type":"bitmap","file":"sculk:font/icons.png","ascent":7,"chars":["${'\\'}uE000"]},{"type":"space","advances":{"${'\\'}uF801":-1}}]}"""
                    .toByteArray(),
            "assets/sculk/textures/font/icons.png" to icon(),
        ),
    )

    // One 8x8 cell inked in columns 0 to 4: an advance of 6.
    private fun icon(): ByteArray {
        val image = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
        for (x in 0 until 5) for (y in 0 until 8) image.setRGB(x, y, 0xFF336699.toInt())
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    // Every kind of asset the pack model writes, at this server's format.
    private fun builtPack(): BuiltPack = PackBuilder("sculkitest")
        .texture(ResourceId.of("sculkitest:item/ruby"), solid(16, 16, 16))
        .texture(ResourceId.of("sculkitest:font/heart"), solid(8, 8, 5))
        .texture(ResourceId.of("sculkitest:entity/equipment/humanoid/ruby"), solid(64, 32, 64))
        .model(ResourceId.of("sculkitest:item/ruby"), ModelFile.generated(ResourceId.of("sculkitest:item/ruby")))
        .itemModel(
            ResourceId.of("sculkitest:ruby"),
            ItemModelDefinition(
                ItemModel.Select(
                    SelectProperty.displayContext(),
                    listOf(SelectCase.of(ItemModel.Model(ResourceId.of("sculkitest:item/ruby"), listOf(Tint.constant(0xFF0000))), "gui")),
                    fallback = ItemModel.Model(ResourceId.of("sculkitest:item/ruby")),
                ),
            ),
        )
        .equipment(ResourceId.of("sculkitest:ruby"), EquipmentModel.armour(ResourceId.of("sculkitest:ruby")))
        .atlas(ResourceId.of("minecraft:blocks"), Atlas(listOf(AtlasSource.single(ResourceId.of("sculkitest:item/ruby")))))
        .sound("ui.click", SoundEvent(listOf(Sound(ResourceId.of("minecraft:random/click"))), subtitle = "subtitles.sculkitest.click"))
        .language(Language("en_us", mapOf("subtitles.sculkitest.click" to "Click")))
        .glyph(GlyphSpec("heart", ResourceId.of("sculkitest:font/heart.png"), ascent = 7))
        .shiftFont()
        .build().getOrThrow()

    private fun solid(width: Int, height: Int, inked: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        for (x in 0 until inked) for (y in 0 until height) image.setRGB(x, y, 0xFFAA2244.toInt())
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onStatus(event: PlayerResourcePackStatusEvent) {
        statusEvents += event.id to "${event.player.name}:${event.status}"
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onJoin(event: PlayerJoinEvent) {
        packs.stack(event.player.uniqueId)?.attempt(packs.joinPacks.single().pack.id)?.let { joinState[event.player.name] = it.state }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onKick(event: PlayerKickEvent) {
        kicks[event.player.name] = PlainTextComponentSerializer.plainText().serialize(event.reason())
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onCommand(event: PlayerCommandPreprocessEvent) {
        commands[event.player.name] = event.isCancelled
    }

    private fun check() {
        try {
            Checks().run()
        } catch (failure: Throwable) {
            results.putIfAbsent("a-loaded-join-pack-walks-every-state", "FAIL: ${failure::class.simpleName}: ${failure.message}")
        }
        dataFolder.mkdirs()
        results.write(File(dataFolder, "results.properties"))
        server.globalRegionScheduler.run(this) { server.shutdown() }
    }

    private inner class Checks {
        private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
        private val configurable = !server.minecraftVersion.startsWith("1.21.4")
        private val joinId = packs.joinPacks.single().pack.id

        fun run() {
            serverSide()
            hosting()
            loaded()
            declined()
            silent()
        }

        private fun serverSide() {
            results.verdict("pack-format-comes-from-the-server-jar") {
                // A release candidate reports "26.4 Release Candidate 2"; it carries its release's format.
                val release = server.minecraftVersion.substringBefore(' ')
                val expected = mapOf("1.21.4" to PackFormat(46), "26.3" to PackFormat(97, 1), "26.4" to PackFormat(104))[release]
                (expected == null || expected == format) to "Minecraft ${server.minecraftVersion}: format $format"
            }
            results.verdict("the-delivery-path-follows-the-api") {
                val expected = if (configurable) PackDelivery.CONFIGURATION else PackDelivery.JOIN
                (packs.delivery == expected) to "Minecraft ${server.minecraftVersion}: ${packs.delivery}"
            }
        }

        private fun hosting() {
            results.verdict("the-host-serves-the-pack-with-its-sha1-and-304") {
                val first = get(joinPack.url)
                val etag = first.headers().firstValue("ETag").orElse("")
                val again = get(joinPack.url, "If-None-Match" to etag)
                val base = host.publicUrl.toString()
                val others = listOf("/", "/health", "/packs/${"0".repeat(40)}.zip", "/packs/join.zip").map { get(URI.create(base + it)).statusCode() }
                val ok = first.statusCode() == 200 && Sha1.of(first.body()) == joinPack.sha1 && etag == "\"${joinPack.sha1}\"" &&
                    again.statusCode() == 304 && again.body().isEmpty() && others.all { it == 404 }
                ok to "200 with ${first.body().size} bytes, ETag $etag, then ${again.statusCode()}; other paths $others"
            }
            results.verdict("glyph-widths-come-from-the-served-pack") {
                val files = PackFiles.fromZip(get(joinPack.url).body()).getOrThrow()
                val widths = FontScanner.scan(files).getOrThrow().glyphWidths()
                (widths.width("") == 6 && widths.width("") == 5) to
                    "icon ${widths.width("")}, icon and negative space ${widths.width("")}"
            }
        }

        private fun loaded() {
            BotDriver("LoadBot", server.port, packs = "LOAD").use { bot ->
                val offered = bot.await("PACK", 60)
                val fetched = bot.await("PACKFETCH", 30)

                val player = awaitPlayer("LoadBot")
                val stack = packs.stack(player)
                val attempt = stack?.attempt(joinId)
                val state = attempt?.let(::awaitState)
                results.verdict("a-loaded-join-pack-walks-every-state") {
                    val walked = attempt?.history == listOf(PackState.OFFERED, PackState.ACCEPTED, PackState.DOWNLOADED, PackState.LOADED)
                    val ok = state == PackState.LOADED && walked && offered.fields[0] == joinId.toString() && offered.fields[3] == "true" &&
                        offered.fields[4] == "Sculk needs this pack, LoadBot" && fetched.fields[1] == "200" && fetched.fields[3] == joinPack.sha1.hex
                    ok to "offer ${offered.fields}, fetch ${fetched.fields}, history ${attempt?.history}"
                }
                results.verdict("the-player-enters-after-the-pack-on-the-configuration-path") {
                    val atJoin = joinState["LoadBot"]
                    if (configurable) {
                        (atJoin == PackState.LOADED) to "state when PlayerJoinEvent fired: $atJoin"
                    } else {
                        (atJoin != null && !atJoin.isTerminal) to "join path: state when PlayerJoinEvent fired: $atJoin"
                    }
                }
                results.verdict("status-events-during-configuration") {
                    val forJoinPack = statusEvents.filter { it.first == joinId }.map { it.second }
                    // A finding, recorded either way: which source carried the configuration-phase statuses.
                    true to "Bukkit PlayerResourcePackStatusEvent for the join pack: ${forJoinPack.size} $forJoinPack; " +
                        "delivery ${packs.delivery}; attempt history ${attempt?.history}"
                }
                results.verdict("an-in-game-offer-is-awaited-and-removed") {
                    val extra = extraPack.descriptor(name, prompt = "<green>Extra for <player>")
                    val inGame = checkNotNull(stack).offer(extra)
                    val shown = bot.await("PACK", 30) { it.fields[0] == extra.id.toString() }
                    val result = awaitState(inGame)
                    stack.remove(extra.id)
                    val popped = bot.await("PACKPOP", 30) { it.fields[0] == extra.id.toString() }
                    val ok = result == PackState.LOADED && shown.fields[4] == "Extra for LoadBot" && shown.fields[3] == "false" &&
                        popped.fields[0] == extra.id.toString() && packs.stack(player)?.attempts?.size == 2
                    ok to "prompt '${shown.fields[4]}', result $result, history ${inGame.history}"
                }
                results.verdict("a-pack-built-from-the-model-loads") {
                    val files = builtFiles
                    val findings = files.check(PackFormatRange(format))
                    val hosted = builtHosted
                    val offered = checkNotNull(stack).offer(hosted.descriptor(name, prompt = "<aqua>Built"))
                    val fetched = bot.await("PACKFETCH", 30) { it.fields[3] == hosted.sha1.hex }
                    val result = awaitState(offered)
                    val scanned = FontScanner.scan(files, "sculkitest:glyphs").getOrThrow().advances
                    val advances = built.glyphs.glyphs.all { scanned[it.character.codePointAt(0)] == it.advance }
                    val ok = findings.isEmpty() && result == PackState.LOADED && fetched.fields[1] == "200" && advances
                    ok to "${files.paths.size} files, findings $findings, fetch ${fetched.fields}, result $result, " +
                        "history ${offered.history}, glyph advances match the scan: $advances"
                }
            }
        }

        private fun declined() {
            BotDriver("DeclineBot", server.port, packs = "DECLINE").use { bot ->
                bot.await("PACKSTATUS", 60)
                val gone = bot.await("DISCONNECTED", 30)
                results.verdict("a-declined-required-pack-kicks-with-the-message") {
                    kickedWith("The Sculk pack is required, DeclineBot (DECLINED)", gone.fields.firstOrNull().orEmpty(), serverKick("DeclineBot"))
                }
            }
        }

        private fun silent() {
            BotDriver("SilentBot", server.port, packs = "SILENT").use { bot ->
                bot.await("PACK", 60)
                val offeredAt = System.nanoTime()
                if (!configurable) {
                    awaitPlayer("SilentBot")
                    Thread.sleep(1_000)
                    bot.command("help")
                }
                val gone = bot.await("DISCONNECTED", 30)
                val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - offeredAt)
                results.verdict("a-silent-client-is-kicked-when-the-hold-times-out") {
                    val (kicked, how) = kickedWith("The Sculk pack is required, SilentBot (TIMED_OUT)", gone.fields.firstOrNull().orEmpty(), serverKick("SilentBot"))
                    (kicked && waited >= KICK_TIMEOUT.inWholeMilliseconds - 1_000) to "$how after ${waited}ms"
                }
                results.verdict("a-held-player-cannot-act-on-the-join-path") {
                    if (configurable) {
                        !joinState.containsKey("SilentBot") to "configuration path: the player never reached the world"
                    } else {
                        (commands["SilentBot"] == true) to "command cancelled while held: ${commands["SilentBot"]}"
                    }
                }
            }
        }

        // The join path kicks a player in the world, which fires PlayerKickEvent; the configuration path refuses the connection.
        private fun serverKick(name: String): String? = if (configurable) null else awaitValue(5.seconds, 100.milliseconds) { kicks[name] }

        private fun awaitPlayer(name: String): UUID =
            checkNotNull(awaitValue(20.seconds, 250.milliseconds) { server.getPlayerExact(name)?.uniqueId }) { "$name never joined" }

        // The suspend await, from this blocking test thread.
        private fun awaitState(attempt: PackAttempt): PackState? {
            val done = CompletableFuture<PackState?>()
            sculk.scope.launch { done.complete(attempt.await(AWAIT).getOrNull()) }
            return done.get(AWAIT.inWholeSeconds + 5, TimeUnit.SECONDS)
        }

        private fun get(url: URI, vararg headers: Pair<String, String>): HttpResponse<ByteArray> {
            val request = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(10))
            headers.forEach { (name, value) -> request.header(name, value) }
            return http.send(request.GET().build(), HttpResponse.BodyHandlers.ofByteArray())
        }

    }

    private companion object {
        val KICK_TIMEOUT = 8.seconds
        val AWAIT = 20.seconds
    }
}
