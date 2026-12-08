@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.leaks.subject

import kotlinx.serialization.Serializable
import net.kyori.adventure.key.Key
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.cache.Cache
import studio.sculk.cache.CacheSettings
import studio.sculk.cache.caffeine.openCaffeine
import studio.sculk.command.command
import studio.sculk.command.paper.commands
import studio.sculk.config.SculkConfig
import studio.sculk.data.Database
import studio.sculk.data.Id
import studio.sculk.data.MigrationScript
import studio.sculk.data.repository
import studio.sculk.data.sqlite.Sqlite
import studio.sculk.dialog.Dialogs
import studio.sculk.dialog.dialog
import studio.sculk.effect.Effects
import studio.sculk.effect.Origin
import studio.sculk.effect.ParticleSpec
import studio.sculk.effect.Shape
import studio.sculk.effect.emitter
import studio.sculk.event.listen
import studio.sculk.event.observe
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.delayTicks
import studio.sculk.execution.withAsync
import studio.sculk.getOrThrow
import studio.sculk.inventory.MenuLayout
import studio.sculk.inventory.Menus
import studio.sculk.inventory.menu
import studio.sculk.item.item
import studio.sculk.network.MessageType
import studio.sculk.network.Network
import studio.sculk.network.NetworkSettings
import studio.sculk.network.PluginMessagingTransport
import studio.sculk.npc.Npcs
import studio.sculk.npc.npc
import studio.sculk.npc.packets.PacketNpcs
import studio.sculk.npc.packets.packetNpcs
import studio.sculk.packet.PacketType
import studio.sculk.packet.Packets
import studio.sculk.packet.packets
import studio.sculk.paper.SculkPaperPlugin
import studio.sculk.permission.PermissionDefault
import studio.sculk.permission.PermissionGroup
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholder.Refresh
import studio.sculk.presentation.Huds
import studio.sculk.presentation.hud
import studio.sculk.resourcepack.ktor.EmbeddedPackHost
import studio.sculk.resourcepack.ktor.PackHostSettings
import studio.sculk.scene.Anchor
import studio.sculk.scene.Scenes
import studio.sculk.scene.scene
import studio.sculk.text.Text
import studio.sculk.text.TranslationFiles
import studio.sculk.web.Routes
import studio.sculk.web.WebResponse
import studio.sculk.web.WebServer
import studio.sculk.web.WebSettings
import studio.sculk.web.ktor.KtorWebEngine
import studio.sculk.world.BatchOptions
import studio.sculk.world.BlockBox
import studio.sculk.world.BlockEdits
import studio.sculk.world.ChunkArea
import studio.sculk.world.WorldKeys
import studio.sculk.world.Worlds
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.Locale
import java.util.Properties
import java.util.concurrent.ConcurrentSkipListMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.minutes

@Serializable
data class SubjectSettings(val greeting: String = "<primary>Leak subject", val visits: Int = 0)

@Serializable
data class Visit(@Id val player: String, val count: Int)

@Serializable
data class Ping(val text: String)

private val PING = MessageType("sculkleaks:ping", Ping.serializer())

/**
 * Uses as much of Sculk as a real plugin does, then waits to be disabled by the watcher. Everything
 * here is owned by the plugin scope and nothing is closed by hand: the suite proves that disabling
 * the plugin releases it all. What each part did is written to `exercised.properties`, which the
 * watcher folds into its own results, so a part that silently did nothing cannot pass for a clean one.
 */
class LeakSubjectPlugin : SculkPaperPlugin() {
    private val exercised = ConcurrentSkipListMap<String, String>()
    private val joins = AtomicInteger()

    override suspend fun start() {
        val text = Text.DEFAULT
        val placeholders = PlaceholderRegistry(sculk.scope)
        val online = placeholders.global("leaks:online", Refresh.UntilInvalidated) { Bukkit.getOnlinePlayers().size }
        placeholders.audience("leaks:name") { (audience as? Player)?.name }

        val settings = SculkConfig.load<SubjectSettings>(dataPath.resolve("config.yml")).getOrThrow()
        sculk.scope.resources.own(settings)
        exercise("config-watch") {
            val watch = settings.watch(sculk.scope) { failure -> logger.warning("config reload failed: $failure") }.getOrThrow()
            sculk.scope.resources.own(watch)
            "watching ${settings.value}"
        }
        exercise("translations") {
            val files = TranslationFiles.load(javaClass.classLoader, "lang", dataPath.resolve("lang"), Locale.ENGLISH, text).getOrThrow()
            files.register(Key.key("sculkleaks", "messages"), sculk.scope.resources)
            "registered ${files.translations}"
        }
        sculk.permissions.register(SubjectPermissions)

        val menus = Menus(sculk)
        val dialogs = Dialogs(sculk, text)
        val huds = Huds(sculk, placeholders, text)
        val layout = hud {
            tabList(header = "<primary>Leaks", footer = "<muted>Online: <leaks_online>")
            bar("leaks", "<warning>Leak subject for <leaks_name>", progress = { 0.5f })
            if (huds.sidebarAvailable) sidebar("<primary>Leaks", "<muted>Online <leaks_online>")
        }
        val panel = menu<Unit>(MenuLayout.chest(3)) {
            this.text = text
            title("<primary>Leak subject")
            // The watcher leaves emeralds here: disabling the plugin must hand them back.
            input(listOf(10, 11))
            render { slot(13, item(Material.DIAMOND) { name = "<primary>Still here" }) { refresh() } }
        }
        val question = dialog("<primary>Leak subject") {
            body("A dialog the plugin is disabled under.")
            button("<primary>Fine")
        }

        sculk.events.listen<PlayerJoinEvent> { event ->
            joins.incrementAndGet()
            online.invalidate()
            huds.show(event.player, layout).getOrThrow()
        }
        sculk.events.listen<PlayerQuitEvent> { online.invalidate() }
        sculk.events.observe<PlayerJoinEvent> { event ->
            delayTicks(5)
            event.player.sendMessage(text.render(settings.value.greeting))
        }

        sculk.commands().register(
            command("leaks") {
                description = "Exercise the leak subject"
                literal("menu") {
                    player {
                        val player = source.uniqueId?.let(Bukkit::getPlayer) ?: fail("<danger>Players only.")
                        menus.open(player, panel, Unit)
                    }
                }
                literal("dialog") {
                    player {
                        val player = source.uniqueId?.let(Bukkit::getPlayer) ?: fail("<danger>Players only.")
                        if (dialogs.isAvailable) dialogs.show(player, question).getOrThrow() else reply("<muted>No dialogs here.")
                    }
                }
            },
        )

        sculk.scope.launch {
            // Startup work waits for the first tick, when every plugin has enabled and the worlds are loaded.
            delayTicks(1)
            try {
                exerciseWorld()
                exercisePresentation(placeholders)
                exerciseStorage()
                exerciseNetworking()
                exercise("async-and-repeating") {
                    val onAsync = withAsync { !Bukkit.isPrimaryThread() }
                    val ticks = AtomicInteger()
                    sculk.scope.launch {
                        while (true) {
                            delayTicks(10)
                            ticks.incrementAndGet()
                        }
                    }
                    sculk.scope.execution.executor.scheduleRepeating(
                        ExecutionContext.Async,
                        20,
                        20,
                        object : studio.sculk.execution.SculkExecutor.Work {
                            override fun run() {
                                ticks.incrementAndGet()
                            }
                        },
                    ).also { sculk.scope.resources.own(it) }
                    "async $onAsync"
                }
            } finally {
                write()
            }
        }
    }

    private suspend fun exerciseWorld() {
        val worlds = Worlds(sculk)
        val world = server.worlds.first()
        val key = WorldKeys.of(world)
        exercise("chunk-ticket") {
            val ticket = worlds.ticket(key, ChunkArea(40, 40, 41, 41)).getOrThrow()
            "held ${ticket.isHeld}"
        }
        exercise("block-batch") {
            val batch = worlds.edit(key, BlockEdits.fill(BlockBox(640, 90, 640, 647, 90, 647), Material.GLASS.createBlockData()), BatchOptions(blocksPerTick = 16))
                .getOrThrow()
            "applied ${batch.await().getOrThrow().applied}"
        }
    }

    private suspend fun exercisePresentation(placeholders: PlaceholderRegistry) {
        val world = server.worlds.first()
        val spawn = world.spawnLocation.clone().add(0.0, 2.0, 0.0)
        exercise("scene") {
            val scenes = Scenes(sculk, placeholders)
            // In the chunks the subject's ticket keeps loaded, so the display entities exist at once.
            val ticketed = org.bukkit.Location(world, 650.0, 100.0, 650.0)
            val shown = scenes.spawn(scene { text("hello", "Online <leaks_online>") }, Anchor.at(ticketed)).getOrThrow()
            repeat(100) { if (!shown.isSpawned) delayTicks(1) }
            check(shown.isSpawned) { "the scene never spawned in its ticketed chunk" }
            "spawned ${shown.isSpawned}"
        }
        exercise("effects") {
            val effects = Effects(sculk)
            effects.emit(emitter(Shape.circle(1.0, density = 2.0), ParticleSpec.dust(org.bukkit.Color.AQUA)) { durationTicks = 72_000 }, Origin.at(spawn))
            "emitting"
        }
        exercise("packets") {
            val packets = packets(sculk).getOrThrow()
            packets.observe(PacketType.BLOCK_CHANGE) { }
            packets.guard(PacketType.BLOCK_CHANGE) { }
            "on ${packets.backend}"
        }
        exercise("npcs") {
            val drawn = packetNpcs(sculk, replacesMannequins = true)
            val npcs = when (drawn) {
                is SculkResult.Success -> Npcs(sculk, drawings = drawn.value)
                is SculkFailure -> Npcs(sculk)
            }
            val guide = npcs.spawn(spawn.clone().add(3.0, -2.0, 0.0), npc { name("<gold>Leak guide") }).getOrThrow()
            "spawned $guide"
        }
    }

    private suspend fun exerciseStorage() {
        exercise("sqlite-with-migrations") {
            Files.createDirectories(dataPath)
            val database = Database.open(sculk.scope, Sqlite.file(dataPath.resolve("leaks.db"))).getOrThrow()
            database.migrate(listOf(MigrationScript(1, "notes", listOf("CREATE TABLE IF NOT EXISTS notes (id INTEGER PRIMARY KEY, body TEXT)"))))
                .getOrThrow()
            val visits = database.repository<Visit, String>("visits").getOrThrow()
            visits.upsert(Visit("subject", 1)).getOrThrow()
            database.transaction { visits.upsert(Visit("subject", 2)).getOrThrow() }.getOrThrow()
            "visits ${visits.findById("subject").getOrThrow()}"
        }
        exercise("caffeine-cache") {
            val cache = Cache.openCaffeine<String, Int>(sculk.scope, CacheSettings(maximumSize = 100, expireAfterWrite = 5.minutes))
            cache.put("a", 1)
            val loaded = cache.get("b") { SculkResult.success(2) }.getOrThrow()
            "loaded $loaded"
        }
    }

    private suspend fun exerciseNetworking() {
        exercise("web-ktor") {
            val routes = Routes.build { get("/hello") { WebResponse.text("hello") } }
            val port = Integer.getInteger("sculk.itest.leaks.webPort", 0)
            val web = WebServer.open(sculk.scope, WebSettings(port), routes, KtorWebEngine()).getOrThrow()
            exercised["web-port"] = web.port.toString()
            "listening on ${web.port}"
        }
        exercise("resourcepack-host") {
            val port = Integer.getInteger("sculk.itest.leaks.packPort", 0)
            val host = EmbeddedPackHost.open(sculk.scope, PackHostSettings(WebSettings(port))).getOrThrow()
            val pack = host.publish("leaks", pack()).getOrThrow()
            exercised["pack-url"] = pack.url.toString()
            "published ${pack.url}"
        }
        exercise("network-plugin-messaging") {
            val settings = NetworkSettings("leaks", Secret("leak-suite-secret-".repeat(2)))
            val network = Network.open(sculk.scope, settings, PluginMessagingTransport(sculk.messaging)).getOrThrow()
            network.listen(PING, ExecutionContext.Async) { _, _ -> }
            "opened ${network.stats()}"
        }
    }

    private fun pack(): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("pack.mcmeta"))
            zip.write("""{"pack":{"pack_format":46,"description":"leaks"}}""".toByteArray())
            zip.closeEntry()
        }
        return bytes.toByteArray()
    }

    private suspend fun exercise(name: String, block: suspend () -> String) {
        exercised[name] = try {
            "PASS (${block()})"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            logger.log(java.util.logging.Level.SEVERE, "Exercising $name failed", failure)
            "FAIL: ${failure::class.simpleName}: ${failure.message}"
        }
    }

    private fun write() {
        Files.createDirectories(dataPath)
        val properties = Properties()
        exercised.forEach { (key, value) -> properties.setProperty(key, value) }
        Files.newBufferedWriter(dataPath.resolve("exercised.properties")).use { properties.store(it, null) }
    }
}

object SubjectPermissions : PermissionGroup("sculkleaks") {
    val use = permission("use", "Exercise the leak subject", PermissionDefault.EVERYONE)
}
