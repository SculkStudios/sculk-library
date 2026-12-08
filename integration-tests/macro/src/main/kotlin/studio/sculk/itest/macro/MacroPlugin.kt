@file:OptIn(studio.sculk.annotation.SculkExperimental::class)

package studio.sculk.itest.macro

import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.Sculk
import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import org.bukkit.Difficulty
import org.bukkit.GameRule
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import studio.sculk.chat.Chat
import studio.sculk.chat.ChatChannel
import studio.sculk.chat.ChatFilters
import studio.sculk.chat.ChatFormat
import studio.sculk.chat.FilterResult
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.inventory.MenuLayout
import studio.sculk.inventory.Menus
import studio.sculk.inventory.menu
import studio.sculk.item.item
import studio.sculk.paper.SculkPaperPlugin
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholder.Refresh
import studio.sculk.presentation.Huds
import studio.sculk.presentation.hud
import studio.sculk.scene.Anchor
import studio.sculk.scene.Scenes
import studio.sculk.scene.Transform
import studio.sculk.scene.Vec3
import studio.sculk.scene.Visibility
import studio.sculk.scene.scene
import java.io.File
import java.io.PrintStream
import java.lang.management.ManagementFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * The macro benchmark: a swarm of clients joins, the server's tick time is recorded for a window
 * with nothing of Sculk running, then again with every viewer's HUD redrawing each tick, half of
 * them in a menu that changes nine slots each tick, scenes with per-viewer text, and the swarm's
 * chat going through Sculk's filters and per-viewer formats. The swarm chats in both windows, so
 * the difference is Sculk's. Writes `results.properties` and stops the server.
 */
class MacroPlugin :
    SculkPaperPlugin(),
    Listener {
    private val results = sortedMapOf<String, String>()
    private val players = ConcurrentHashMap<String, Player>()
    private val viewers = Integer.getInteger("sculk.itest.macro.viewers", 50)
    private val seconds = Integer.getInteger("sculk.itest.macro.seconds", 60).toLong()
    private val warmup = Integer.getInteger("sculk.itest.macro.warmup", 15).toLong()
    // A subset of hud, menus, scenes and chat attributes the cost to one surface.
    private val features = System.getProperty("sculk.itest.macro.features", "hud,menus,scenes,chat").split(',').map(String::trim).toSet()
    private val folia = runCatching { Class.forName("io.papermc.paper.threadedregions.RegionizedServer") }.isSuccess

    override suspend fun start() {
        server.pluginManager.registerEvents(this, this)
        server.globalRegionScheduler.runDelayed(
            this,
            {
                // A still world: no mobs, weather or time to vary the tick between the two windows.
                server.worlds.forEach { world ->
                    world.difficulty = Difficulty.PEACEFUL
                    world.setGameRule(GameRule.DO_MOB_SPAWNING, false)
                    world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, false)
                    world.setGameRule(GameRule.DO_WEATHER_CYCLE, false)
                }
                val spawn = server.worlds.first().spawnLocation
                thread(name = "macro") { run(spawn) }
            },
            20,
        )
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        players[event.player.name] = event.player
    }

    private fun run(spawn: Location) {
        var swarm: Process? = null
        try {
            swarm = startSwarm()
            val input = PrintStream(swarm.outputStream, true, Charsets.UTF_8)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30 + viewers / 5L)
            while (players.size < viewers && System.nanoTime() < deadline) Thread.sleep(250)
            val joined = players.values.filter { it.isOnline }
            results["viewers-joined"] = (if (joined.size == viewers) "PASS: " else "FAIL: only ") + "${joined.size} of $viewers"
            if (joined.isEmpty()) return
            input.println("CHAT $CHAT_PER_SECOND")
            val ticks: TickTimes = if (folia) FoliaTickTimes(this, spawn) else PaperTickTimes(this)

            val baseline = measure("baseline", ticks)
            // A runtime of its own, so closing it ends every HUD, menu, scene and chat listener of the busy window.
            val owner = Sculk.attach(this).also { sculk.scope.resources.onClose(it::close) }
            val load = Load(owner, joined, spawn)
            val busy = measure("sculk", ticks)
            load.close()
            owner.close()
            input.println("CHAT 0")

            results["load"] = "PASS: features $features: ${joined.size} HUDs redrawn every tick${if (load.sidebar) " (sidebar included)" else " (no sidebar)"}, " +
                "${load.menus} menus changing 9 slots every tick, $SCENES scenes with per-viewer text for every viewer " +
                "(${SCENES * joined.size} text displays), $CHAT_PER_SECOND chat messages a second through 3 filters; " +
                "${seconds}s windows after ${warmup}s of warm-up, ${if (folia) "Folia" else "Paper"} on Java ${Runtime.version().feature()}"
            val added = busy.ticks.mean - baseline.ticks.mean
            val p95 = busy.ticks.percentile(95.0) - baseline.ticks.percentile(95.0)
            // The server keeps 20 TPS while a tick fits in 50 ms; fail only when Sculk's load breaks that.
            results["sculk-cost"] = (if (busy.ticks.percentile(95.0) < 50.0) "PASS: " else "FAIL: past 50 ms, ") +
                "%+.2f ms mean (%+.0f%%), %+.2f ms p95, %+.0f MB/s allocated, %+.2f cores".format(
                    added,
                    added / baseline.ticks.mean * 100,
                    p95,
                    busy.allocatedMbPerSecond - baseline.allocatedMbPerSecond,
                    busy.cores - baseline.cores,
                )
        } catch (failure: Throwable) {
            results.putIfAbsent("mspt-sculk", "FAIL: ${failure::class.simpleName}: ${failure.message}")
            logger.log(java.util.logging.Level.SEVERE, "The macro benchmark failed", failure)
        } finally {
            write()
            swarm?.let { process ->
                runCatching { PrintStream(process.outputStream, true, Charsets.UTF_8).println("QUIT") }
                if (!process.waitFor(10, TimeUnit.SECONDS)) process.destroyForcibly()
            }
            server.globalRegionScheduler.run(this) { server.shutdown() }
        }
    }

    private class Window(val ticks: TickSample, val allocatedMbPerSecond: Double, val cores: Double, val gcs: Long, val gcMillis: Long)

    private fun measure(name: String, ticks: TickTimes): Window {
        Thread.sleep(TimeUnit.SECONDS.toMillis(warmup))
        val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val os = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
        val gcs = ManagementFactory.getGarbageCollectorMXBeans()
        val allocated = threads.totalThreadAllocatedBytes
        val cpu = os.processCpuTime
        val gcCount = gcs.sumOf { it.collectionCount }
        val gcTime = gcs.sumOf { it.collectionTime }
        val wall = System.nanoTime()
        ticks.start()
        Thread.sleep(TimeUnit.SECONDS.toMillis(seconds))
        val sample = ticks.stop()
        val elapsed = (System.nanoTime() - wall) / 1e9
        val window = Window(
            sample,
            (threads.totalThreadAllocatedBytes - allocated) / elapsed / (1024 * 1024),
            (os.processCpuTime - cpu) / 1e9 / elapsed,
            gcs.sumOf { it.collectionCount } - gcCount,
            gcs.sumOf { it.collectionTime } - gcTime,
        )
        results["mspt-$name"] = (if (sample.ticks > 0) "PASS: " else "FAIL: no ticks recorded, ") +
            "$sample; %.0f MB/s allocated, %.2f cores, %d GCs taking %d ms".format(window.allocatedMbPerSecond, window.cores, window.gcs, window.gcMillis)
        logger.info("Macro $name: ${results["mspt-$name"]}")
        return window
    }

    /** Everything Sculk runs during the busy window, all owned by [owner]. */
    private inner class Load(private val owner: PaperRuntime, joined: List<Player>, spawn: Location) {
        private val tasks = CopyOnWriteArrayList<ScheduledTask>()
        private val tick = AtomicLong()
        val sidebar: Boolean
        val menus: Int

        init {
            val placeholders = PlaceholderRegistry(owner.scope)
            val tickTag = placeholders.global("macro:tick", Refresh.UntilInvalidated) { tick.get() }
            val secondsTag = placeholders.global("macro:seconds", Refresh.UntilInvalidated) { tick.get() / 20 }
            val coins = placeholders.audience("macro:coins", Refresh.UntilInvalidated) { (audience as? Player)?.name?.length?.times(tick.get() / 20) }
            placeholders.audience("macro:name", Refresh.Live) { (audience as? Player)?.name }
            placeholders.global("macro:online", Refresh.UntilInvalidated) { joined.size }
            tasks += server.globalRegionScheduler.runAtFixedRate(this@MacroPlugin, { _ ->
                val now = tick.incrementAndGet()
                tickTag.invalidate()
                if (now % 20 == 0L) {
                    secondsTag.invalidate()
                    coins.invalidate()
                }
            }, 1, 1)

            val huds = Huds(owner, placeholders)
            sidebar = "hud" in features && huds.sidebarAvailable
            val layout = hud {
                actionBar("<primary>Coins <value><macro_coins></value>")
                bar("event", "<warning>Event <muted>tick <macro_tick>", progress = { (tick.get() % 200) / 200f })
                tabList("<primary>Sculk <muted>· <macro_online> online", "<muted>tick <macro_tick>")
                if (sidebar) {
                    sidebar(
                        "<gradient:#8B7CF6:#5EC4D6>Sculk</gradient>",
                        "<muted>Name <secondary><macro_name>",
                        "<muted>Coins <value><macro_coins></value>",
                        "<muted>Online <value><macro_online></value>",
                        "",
                        "<muted>Tick <value><macro_tick></value>",
                        "<muted>Uptime <value><macro_seconds>s</value>",
                        "",
                        "<primary>play.example.net",
                    )
                }
            }
            if ("hud" in features) joined.forEach { huds.show(it, layout).getOrThrow() }

            val menuHolders = Menus(owner)
            val pane = item(Material.GRAY_STAINED_GLASS_PANE) { name = "<muted>Shop" }
            val frames = listOf(Material.EMERALD, Material.DIAMOND, Material.GOLD_INGOT, Material.IRON_INGOT).map { type ->
                item(type) {
                    name = "<primary>Offer"
                    lore("<muted>Changes every tick", "<muted>Click to buy")
                }
            }
            val shop = menu<Long>(MenuLayout.chest(6)) {
                title("<primary>Shop")
                render { state ->
                    for (slot in 0 until 54) slot(slot, if (slot < 9) frames[((state + slot) % frames.size).toInt()] else pane) {}
                }
            }
            val inMenus = if ("menus" in features) joined.take(joined.size / 2) else emptyList()
            menus = inMenus.size
            inMenus.forEach { player ->
                val session = menuHolders.open(player, shop, 0L)
                tasks += player.scheduler.runAtFixedRate(this@MacroPlugin, { _ -> session.update { it + 1 } }, null, 2, 1) ?: error("$player left")
            }

            val scenes = Scenes(owner, placeholders)
            val ids = joined.map { it.uniqueId }
            val board = scene {
                text("title", "<primary>Leaderboard <muted>· <macro_seconds>s") { transform = Transform(translation = Vec3(0f, 0.6f, 0f)) }
                text("you", "<secondary><macro_name></secondary> has <value><macro_coins></value> coins", perViewer = true)
            }
            repeat(if ("scenes" in features) SCENES else 0) { index ->
                scenes.spawn(board, Anchor.at(spawn.clone().add(index * 3.0 - 6.0, 2.0, 4.0)), Visibility.only(ids)).getOrThrow()
            }

            val format = ChatFormat { _, viewer ->
                if (viewer?.hasPermission("macro.staff") == true) "<muted>[G]</muted> <sender>: <message>" else "<sender><muted>:</muted> <message>"
            }
            if ("chat" in features) {
                val chat = Chat(owner, defaultChannel = ChatChannel("global", format))
                chat.filter(ChatFilters.antiSpam())
                chat.filter(ChatFilters.links())
                chat.filter({ input -> if ("forbidden" in input.text) FilterResult.Block("Not that word.") else FilterResult.Allow })
            }
        }

        fun close() {
            tasks.forEach { it.cancel() }
        }
    }

    private fun startSwarm(): Process {
        val jar = requireNotNull(System.getProperty("sculk.itest.bot.jar")) { "this server was not started with a test client" }
        val java = requireNotNull(System.getProperty("sculk.itest.bot.java")) { "this server was not started with a test client" }
        val command = listOf(java, "-Xmx512m", "-cp", jar, "studio.sculk.itest.bot.SwarmKt", "127.0.0.1", server.port.toString(), "Load", viewers.toString())
        val log = File("swarm.log")
        val process = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.to(log)).start()
        return process
    }

    private fun write() {
        dataFolder.mkdirs()
        File(dataFolder, "results.properties").writeText(results.entries.joinToString("\n", postfix = "\n") { (key, value) -> "$key=$value" })
    }

    private companion object {
        const val SCENES = 5
        const val CHAT_PER_SECOND = 5
    }
}
