package studio.sculk.itest.leaks

import com.sun.management.HotSpotDiagnosticMXBean
import net.kyori.adventure.translation.GlobalTranslator
import org.bukkit.Bukkit
import org.bukkit.Material
import org.bukkit.command.PluginIdentifiableCommand
import org.bukkit.entity.Item
import org.bukkit.entity.Player
import org.bukkit.event.HandlerList
import org.bukkit.inventory.ItemStack
import org.bukkit.plugin.java.JavaPlugin
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.bot.BotEvent
import studio.sculk.itest.harness.awaitTrue
import java.io.File
import java.lang.management.ManagementFactory
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URI
import java.util.Properties
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import studio.sculk.itest.harness.Scenarios
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Proves that a plugin built on Sculk can be disabled without leaking. The subject plugin uses most
 * of Sculk while a real client is on the server; this plugin then disables it through Paper's
 * plugin manager, removes it from the manager the way `/reload` does, and checks that nothing of
 * it remains: no listener, command, task, channel, service, permission, chunk ticket or translation
 * source, no thread, and, after a bounded garbage-collection loop, not its class loader, of which it
 * holds only a weak reference. When the loader survives it writes a heap dump for the build to find
 * the paths that keep it. Writes `results.properties` and stops the server.
 */
class LeakWatcherPlugin : JavaPlugin() {
    private val results = Scenarios(passDetail = true)
    private val baseline = HashSet<Long>()

    override fun onEnable() {
        Thread.getAllStackTraces().keys.forEach { baseline += it.threadId() }
        server.globalRegionScheduler.runDelayed(this, { thread(name = "leak-watcher") { watch() } }, 20)
    }

    private fun watch() {
        try {
            val exercised = awaitExercised()
            exercised.forEach { (key, value) -> if (key != "web-port" && key != "pack-url") results["subject-$key"] = value }
            BotDriver("LeakBot", server.port).use { bot ->
                bot.await("JOINED", 60)
                val bar = bot.await("BOSSBAR", 60) { it.fields[1] == "ADD" }.fields[0]
                bot.command("leaks dialog")
                val player = checkNotNull(server.getPlayerExact("LeakBot")) { "LeakBot never joined" }
                onMain { player.inventory.setItem(0, ItemStack(Material.EMERALD, 30)) }
                bot.command("leaks menu")
                bot.await("WINDOW", 30)
                bot.await("CONTENT")
                // The emeralds go into the subject's input slots, 10 and 11, from the first hotbar slot below its three rows.
                bot.click(54)
                bot.click(10, "RIGHT")
                bot.click(11)
                awaitTrue(15.seconds, describe = { "the emeralds never left the player's inventory" }) {
                    onMain { emeralds(player) == 0 && player.itemOnCursor.isEmpty }
                }
                results.verdict("the-subjects-servers-answer") {
                    val web = fetch("http://127.0.0.1:${exercised.getValue("web-port")}/hello")
                    val pack = fetch(exercised.getValue("pack-url"))
                    (web == 200 && pack == 200) to "web $web, pack $pack"
                }
                val loader = disable()
                results.verdict("what-the-player-saw-is-taken-down") {
                    val closed = bot.sees("CLOSED", 10_000) { true }
                    // The removal may arrive before the close, so the events already passed over count too.
                    val removal: (BotEvent) -> Boolean = { it.fields[0] == bar && it.fields[1] == "REMOVE" }
                    val removed = bot.count("BOSSBAR", removal) > 0 || bot.sees("BOSSBAR", 5_000, removal)
                    (closed && removed) to "menu closed $closed, boss bar removed $removed"
                }
                results.verdict("input-items-come-back-when-the-plugin-disables") {
                    val held = onMain { emeralds(player) }
                    val dropped = onMain { player.getNearbyEntities(8.0, 8.0, 8.0).filterIsInstance<Item>().map { it.itemStack.toString() } }
                    (held == 30 && dropped.isEmpty()) to "the player holds $held emeralds, dropped $dropped"
                }
                results.verdict("the-subjects-servers-stop") {
                    val web = runCatching { fetch("http://127.0.0.1:${exercised.getValue("web-port")}/hello") }
                    val pack = runCatching { fetch(exercised.getValue("pack-url")) }
                    (web.isFailure && pack.isFailure) to "web ${web.getOrNull() ?: web.exceptionOrNull()}, pack ${pack.getOrNull() ?: pack.exceptionOrNull()}"
                }
                // The player stays online while the loader is collected: per-player state must not hold it either.
                collect(loader)
            }
        } catch (failure: Throwable) {
            results.putIfAbsent("classloader-is-collected", "FAIL: ${failure::class.simpleName}: ${failure.message}")
            logger.log(java.util.logging.Level.SEVERE, "The leak check stopped early", failure)
        }
        write()
        server.globalRegionScheduler.run(this) { server.shutdown() }
    }

    private fun awaitExercised(): Map<String, String> {
        val file = File(server.pluginsFolder, "$SUBJECT/exercised.properties")
        awaitTrue(180.seconds, 500.milliseconds, describe = { "$SUBJECT never reported what it exercised" }) { file.isFile }
        // The subject writes the file in one go but not atomically: let it finish.
        Thread.sleep(500)
        val properties = Properties().apply { file.reader().use(::load) }
        return properties.stringPropertyNames().associateWith(properties::getProperty)
    }

    private fun emeralds(player: Player): Int =
        (player.inventory.contents.toList() + player.itemOnCursor).filterNotNull().filter { it.type == Material.EMERALD }.sumOf { it.amount }

    // Paper only (this suite never runs on Folia): the global region is the main thread.
    private fun <T> onMain(read: () -> T): T {
        val result = CompletableFuture<T>()
        server.globalRegionScheduler.execute(this) { result.complete(read()) }
        return result.get(10, TimeUnit.SECONDS)
    }

    /** Disables the subject on the main thread and checks its registrations there; returns only a weak reference to its loader. */
    private fun disable(): WeakReference<ClassLoader> {
        val done = CompletableFuture<WeakReference<ClassLoader>>()
        server.globalRegionScheduler.execute(this) {
            try {
                val subject = checkNotNull(server.pluginManager.getPlugin(SUBJECT)) { "$SUBJECT is not loaded" }
                check(subject.isEnabled) { "$SUBJECT was disabled before the check: it failed to start" }
                val loader = WeakReference(subject.javaClass.classLoader)
                server.pluginManager.disablePlugin(subject)
                Registrations.check(subject, results)
                results["the-subject-is-forgotten-like-on-reload"] = PaperUnload.forget(subject).let { removed ->
                    if ("plugins" in removed && "lookupNames" in removed) "PASS (removed from $removed)" else "FAIL: removed only from $removed"
                }
                // Paper's cancelTasks queues a task that names the plugin, and CraftScheduler keeps the newest task
                // it was handed as its queue's head until another arrives, which any plugin's next task does; a busy
                // server always sends one, this idle one is sent one (COMPATIBILITY.md).
                server.scheduler.runTask(this, Runnable {})
                done.complete(loader)
            } catch (failure: Throwable) {
                done.completeExceptionally(failure)
            }
        }
        return done.get(60, TimeUnit.SECONDS)
    }

    private fun collect(loader: WeakReference<ClassLoader>) {
        // Threads end asynchronously after their executors shut down; give them the same bounded time as the collector.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(COLLECT_SECONDS)
        var attempts = 0
        while (loader.get() != null && System.nanoTime() < deadline) {
            attempts++
            System.gc()
            Thread.sleep(250)
        }
        val owned = threadsOf(loader)
        results["no-thread-of-the-subject-survives"] = if (owned.isEmpty()) "PASS (none)" else "FAIL: $owned"
        val fresh = Thread.getAllStackTraces().keys.filter { it.threadId() !in baseline && it.isAlive }
        val suspects = fresh.filter { SUSPECT.containsMatchIn(it.name) }.map { describe(it) }
        results["no-framework-thread-survives"] = if (suspects.isEmpty()) "PASS (new threads since enable: ${fresh.map { it.name }.sorted()})" else "FAIL: $suspects"
        if (loader.get() == null) {
            results["classloader-is-collected"] = "PASS (after $attempts collections)"
            return
        }
        val dump = File(HEAP_DUMP).absoluteFile
        dump.delete()
        ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean::class.java).dumpHeap(dump.path, true)
        results["classloader-is-collected"] = "FAIL: still reachable after $attempts collections in ${COLLECT_SECONDS}s; heap dump ${dump.name} " +
            "is analysed by the build"
    }

    private fun threadsOf(reference: WeakReference<ClassLoader>): List<String> {
        val loader = reference.get() ?: return emptyList()
        return Thread.getAllStackTraces().keys
            .filter { it.isAlive && (it.javaClass.classLoader === loader || it.contextClassLoader === loader) }
            .map { describe(it) }
    }

    private fun describe(thread: Thread): String = "'${thread.name}' (${thread.javaClass.name}, ${thread.state})"

    private fun fetch(url: String): Int {
        val connection = URI.create(url).toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        try {
            connection.inputStream.use { it.readAllBytes() }
            return connection.responseCode
        } finally {
            connection.disconnect()
        }
    }

    private fun write() = results.write(File(dataFolder, "results.properties"))

    internal companion object {
        const val SUBJECT = "SculkLeakSubject"
        const val HEAP_DUMP = "leak-heap.hprof"
        private const val COLLECT_SECONDS = 30L

        // Threads Sculk or the libraries it wraps start; any of them alive after the disable is a leak.
        private val SUSPECT = Regex("(?i)sculk|hikari|ktor|DefaultDispatcher|kotlinx|caffeine|sqlite|packetevents|lettuce|okhttp|jda")
    }
}

/** Every registration the server keeps per plugin, checked right after the disable. */
private object Registrations {
    fun check(subject: org.bukkit.plugin.Plugin, results: MutableMap<String, String>) {
        val server = Bukkit.getServer()
        fun record(name: String, left: () -> List<Any?>) {
            val remaining = left()
            results[name] = if (remaining.isEmpty()) "PASS (none)" else "FAIL: ${remaining.map { it.toString() }}"
        }
        record("no-listener-remains") { HandlerList.getHandlerLists().flatMap { list -> list.registeredListeners.filter { it.plugin === subject } } }
        record("no-command-remains") {
            server.commandMap.knownCommands.filter { (label, command) ->
                label.substringAfter(':') == "leaks" || (command as? PluginIdentifiableCommand)?.plugin === subject
            }.keys.toList()
        }
        record("no-scheduled-task-remains") {
            server.scheduler.pendingTasks.filter { it.owner === subject } + server.scheduler.activeWorkers.filter { it.owner === subject }
        }
        record("no-plugin-channel-remains") {
            server.messenger.getIncomingChannelRegistrations(subject).map { it.channel } + server.messenger.getOutgoingChannels(subject)
        }
        record("no-service-remains") { server.servicesManager.getRegistrations(subject) }
        record("no-permission-remains") { server.pluginManager.permissions.filter { it.name.startsWith("sculkleaks.") }.map { it.name } }
        record("no-chunk-ticket-remains") {
            server.worlds.filter { world -> world.pluginChunkTickets.containsKey(subject) }.map { it.name }
        }
        record("no-translation-source-remains") { GlobalTranslator.translator().sources().filter { it.name().namespace() == "sculkleaks" }.map { it.name() } }
    }
}
