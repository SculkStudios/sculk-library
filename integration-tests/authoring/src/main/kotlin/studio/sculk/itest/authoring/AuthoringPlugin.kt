@file:OptIn(SculkExperimental::class)

package studio.sculk.itest.authoring

import io.papermc.paper.event.player.AsyncChatEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.future.asCompletableFuture
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Bukkit
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.Expiry
import studio.sculk.event.listen
import studio.sculk.event.next
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.WrongContextException
import studio.sculk.itest.bot.BotDriver
import studio.sculk.itest.harness.Scenarios
import studio.sculk.paper.EntityMetadata
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.PlayerScopes
import studio.sculk.paper.Sculk
import studio.sculk.paper.SculkPaperPlugin
import studio.sculk.paper.findService
import studio.sculk.paper.publishService
import studio.sculk.paper.requireGlobal
import studio.sculk.state.MetaKey
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** An event the suite fires itself on the global region. */
class PingEvent(val number: Int) : Event() {
    override fun getHandlers(): HandlerList = HANDLERS

    companion object {
        private val HANDLERS = HandlerList()

        // Bukkit finds a handler list through this static method by reflection.
        @JvmStatic
        fun getHandlerList(): HandlerList = HANDLERS
    }
}

/** The API the suite publishes through the ServicesManager, as a plugin with an API would. */
interface GreetingApi {
    fun greet(name: String): String
}

/**
 * Checks the authoring features on a real server with a real client: events.next, expiring handlers,
 * player scopes and metadata, published services, the development thread checker and inspection.
 * Writes `results.properties` and stops the server.
 */
class AuthoringPlugin :
    SculkPaperPlugin(),
    Listener {
    private val results = Scenarios()
    private val joined = ConcurrentHashMap<String, CompletableFuture<Player>>()
    private lateinit var dev: PaperRuntime

    override suspend fun start() {
        dev = Sculk.attach(this, developmentMode = true).also { sculk.scope.resources.onClose(it::close) }
        server.pluginManager.registerEvents(this, this)
        server.globalRegionScheduler.runDelayed(this, { thread(name = "authoring-check") { check() } }, 20)
    }

    @EventHandler
    fun onJoin(event: PlayerJoinEvent) {
        future(event.player.name).complete(event.player)
    }

    private fun future(name: String): CompletableFuture<Player> = joined.computeIfAbsent(name) { CompletableFuture() }

    private fun check() {
        try {
            BotDriver("SculkBot", server.port).use { bot ->
                bot.await("JOINED", 60)
                val player = future("SculkBot").get(30, TimeUnit.SECONDS)
                checks(bot, player)
            }
        } catch (failure: Throwable) {
            results.putIfAbsent(
                "next-returns-the-players-next-chat-message-in-the-callers-context",
                "FAIL: ${failure::class.simpleName}: ${failure.message}",
            )
        }
        dataFolder.mkdirs()
        results.write(File(dataFolder, "results.properties"))
        server.globalRegionScheduler.run(this) { server.shutdown() }
    }

    private fun <T> on(context: ExecutionContext = ExecutionContext.Global, block: suspend CoroutineScope.() -> T): CompletableFuture<T> =
        dev.scope.async(dev.scope.execution.dispatcher(context), block = block).asCompletableFuture()

    private fun handlerCount(): Int = dev.events.handlers().size

    private fun awaitCondition(seconds: Long = 15, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (System.nanoTime() < deadline) {
            if (condition()) return true
            Thread.sleep(50)
        }
        return condition()
    }

    private fun checks(bot: BotDriver, player: Player) {
        results.verdict("next-returns-the-players-next-chat-message-in-the-callers-context") {
            val before = handlerCount()
            val waiting = on {
                val reply = dev.events.next<AsyncChatEvent>(30.seconds) { it.player.uniqueId == player.uniqueId }
                reply?.let { PlainTextComponentSerializer.plainText().serialize(it.message()) } to Bukkit.isGlobalTickThread()
            }
            awaitCondition { handlerCount() > before }
            bot.chat("hello next")
            val (text, onGlobal) = waiting.get(30, TimeUnit.SECONDS)
            val cleaned = awaitCondition { handlerCount() == before }
            (text == "hello next" && onGlobal && cleaned) to "got '$text', resumed on global: $onGlobal, handler removed: $cleaned"
        }
        results.verdict("next-returns-null-after-its-timeout-and-leaves-no-handler") {
            val before = handlerCount()
            val reply = on { dev.events.next<PingEvent>(200.milliseconds) }.get(10, TimeUnit.SECONDS)
            (reply == null && handlerCount() == before) to "got $reply, handlers $before -> ${handlerCount()}"
        }
        results.verdict("an-expiring-handler-runs-for-its-calls-and-unregisters") {
            val before = handlerCount()
            val seen = CopyOnWriteArrayList<Int>()
            dev.events.listen<PingEvent>(filter = { it.number != 2 }, expiry = Expiry(calls = 2)) { seen += it.number }
            on { (1..5).forEach { server.pluginManager.callEvent(PingEvent(it)) } }.get(10, TimeUnit.SECONDS)
            (seen == listOf(1, 3) && handlerCount() == before) to "saw $seen, handlers $before -> ${handlerCount()}"
        }
        results.verdict("a-published-service-is-found-and-gone-when-its-scope-closes") {
            val api = object : GreetingApi {
                override fun greet(name: String): String = "Hello, $name"
            }
            val scope = dev.scope.child("api")
            on { dev.publishService<GreetingApi>(api, scope = scope) }.get(10, TimeUnit.SECONDS)
            val found = server.servicesManager.load(GreetingApi::class.java)
            val viaSculk = sculk.findService<GreetingApi>()
            on { scope.close() }.get(10, TimeUnit.SECONDS)
            val after = server.servicesManager.load(GreetingApi::class.java)
            (found === api && viaSculk === api && after == null) to "found $found, via Sculk $viaSculk, after close $after"
        }
        playerScopes(bot, player)
        results.verdict("the-thread-checker-names-the-call-site-and-the-fix") {
            val refused = on(ExecutionContext.Async) {
                try {
                    dev.threads.requireGlobal("change the weather")
                    null
                } catch (wrong: WrongContextException) {
                    wrong.message
                }
            }.get(10, TimeUnit.SECONDS).orEmpty()
            val allowed = on { runCatching { dev.threads.requireGlobal("change the weather") }.isSuccess }.get(10, TimeUnit.SECONDS)
            val production = on(ExecutionContext.Async) { runCatching { sculk.threads.requireGlobal("x") }.isSuccess }.get(10, TimeUnit.SECONDS)
            val named = "AuthoringPlugin" in refused && refused.endsWith("Wrap it in withGlobal { }.")
            (named && allowed && production == !sculk.developmentMode) to "refused '$refused', allowed $allowed, production passed $production"
        }
        results.verdict("inspect-lists-handlers-with-where-they-were-registered") {
            val probe = dev.events.listen<PingEvent> {}
            val live = dev.inspect()
            probe.close()
            val ours = live.handlers.filter { it.registeredAt?.className?.startsWith("studio.sculk.itest.authoring") == true }
            (ours.isNotEmpty() && live.scopes.all().isNotEmpty()) to "handlers ${live.handlers}"
        }
    }

    private fun playerScopes(bot: BotDriver, player: Player) {
        val scopes = PlayerScopes(dev)
        val metadata = EntityMetadata(dev)
        val visits = MetaKey<Int>("visits")
        val before = handlerCount()
        val seen = CopyOnWriteArrayList<String>()
        var scopeClosed = false
        var metadataCleared = false
        try {
            BotDriver("Leaver", server.port).use { leaver ->
                leaver.await("JOINED", 60)
                val leaving = future("Leaver").get(30, TimeUnit.SECONDS)
                scopes.events(leaving).listen<AsyncChatEvent> { event -> seen += event.player.name }
                metadata.set(leaving, visits, 3)
                bot.chat("not about Leaver")
                leaver.chat("about Leaver")
                awaitCondition { seen.isNotEmpty() }
                Thread.sleep(500)
                check(metadata.get(leaving, visits) == 3) { "the value was not stored" }
                leaver.close()
                scopeClosed = awaitCondition { scopes.open == 0 && handlerCount() == before }
                metadataCleared = awaitCondition { metadata.get(leaving, visits) == null }
            }
        } catch (failure: Exception) {
            seen += "failed: $failure"
        }
        results.verdict("player-scope-handlers-see-only-their-player-and-end-on-quit") {
            (seen == listOf("Leaver") && scopeClosed) to "saw $seen, scope closed and handlers gone: $scopeClosed (${handlerCount()} vs $before)"
        }
        results.verdict("entity-metadata-is-cleared-when-the-player-quits") { metadataCleared to "values still there after quit" }
    }
}
