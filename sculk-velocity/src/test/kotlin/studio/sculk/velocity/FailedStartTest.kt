package studio.sculk.velocity

import com.velocitypowered.api.event.EventManager
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent
import com.velocitypowered.api.plugin.PluginContainer
import com.velocitypowered.api.plugin.PluginDescription
import com.velocitypowered.api.proxy.ProxyServer
import com.velocitypowered.api.util.ProxyVersion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.slf4j.Logger
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.withAsync
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.util.Optional
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

/** What a proxy plugin whose start fails leaves behind, on a real executor. */
@OptIn(SculkExperimental::class)
class FailedStartTest {
    private val workers = Executors.newFixedThreadPool(4)
    private val logged = CopyOnWriteArrayList<String>()
    private val events = CopyOnWriteArrayList<String>()
    private val closed = CountDownLatch(1)
    private var plugin: Any? = null

    private val container = fake<PluginContainer> { method ->
        when (method) {
            "getDescription" -> fake<PluginDescription> { if (it == "getId") "failing" else null }
            "getInstance" -> Optional.ofNullable(plugin)
            "getExecutorService" -> workers
            else -> null
        }
    }

    private val proxy = fake<ProxyServer> { method ->
        when (method) {
            "getVersion" -> ProxyVersion("Velocity", "Test", "4")
            "getEventManager" -> fake<EventManager> { null }
            else -> null
        }
    }

    private val logger = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Logger::class.java)) { _, _, args ->
        args?.firstOrNull()?.let { logged += it.toString() }
        null
    } as Logger

    /** Owns a store with a last write, then runs [begin]. */
    private open inner class Plugin(private val begin: suspend () -> Unit) :
        SculkVelocityPlugin(proxy, logger, Path.of("unused"), container) {
        override suspend fun start() {
            sculk.scope.resources.onClose {
                events += "store closed"
                closed.countDown()
            }
            sculk.scope.onClose { events += "saved" }
            begin()
        }

        override fun stop() {
            sculk.log.info("Goodbye.")
            events += "stopped"
        }
    }

    @AfterEach
    fun `stop the workers`() {
        workers.shutdownNow()
    }

    @Test
    fun `a start that fails at once stops the plugin and runs its close actions without waiting for itself`() {
        initialize(Plugin { error("no database") })
        assertClosedOnce()
    }

    @Test
    fun `a start that fails after suspending stops the plugin and runs its close actions without waiting for itself`() {
        initialize(
            Plugin {
                withAsync { delay(1.milliseconds) }
                error("no database")
            },
        )
        assertClosedOnce()
    }

    @Test
    fun `a start that meets a missing class is a failed start`() {
        initialize(Plugin { throw NoClassDefFoundError("optional/Api") })
        assertClosedOnce()
    }

    @Test
    fun `a stop that meets a missing class after a failed start is reported and the plugin still closes`() {
        initialize(
            object : Plugin({ error("no database") }) {
                override fun stop() = throw NoClassDefFoundError("optional/Api")
            },
        )
        assertTrue(closed.await(10, TimeUnit.SECONDS), "the runtime never closed: $events, $logged")
        assertEquals(2, logged.size, "$logged")
        assertEquals("failing failed to stop after its failed start.", logged.last())
    }

    @Test
    fun `a start that times out is a failed start`() {
        initialize(Plugin { withTimeout(1.milliseconds) { delay(10_000.milliseconds) } })
        assertClosedOnce()
    }

    @Test
    fun `a proxy that shuts down as the start fails stops and closes the plugin once`() {
        val failing = CountDownLatch(1)
        val started = Plugin {
            withAsync { failing.await(10, TimeUnit.SECONDS) }
            error("no database")
        }
        initialize(started)
        failing.countDown()
        started.handle("onProxyShutdown", ProxyShutdownEvent())
        assertTrue(closed.await(10, TimeUnit.SECONDS))
        assertEquals(1, events.count { it == "stopped" }, "$events")
        assertEquals(1, events.count { it == "saved" }, "$events")
        assertEquals(1, events.count { it == "store closed" }, "$events")
        assertTrue(events.indexOf("saved") < events.indexOf("store closed"), "$events")
    }

    private fun assertClosedOnce() {
        assertTrue(closed.await(10, TimeUnit.SECONDS), "the runtime never closed: $events, $logged")
        assertEquals(listOf("stopped", "saved", "store closed"), events)
        assertEquals(2, logged.size, "only the failed start is reported: $logged")
        assertTrue(logged.first().startsWith("failing failed to start."), logged.first())
        assertEquals("Goodbye.", logged.last())
    }

    @Test
    fun `stop reaches the runtime when the proxy shuts down, and afterwards nothing does`() {
        val created = Plugin { }
        initialize(created)
        created.handle("onProxyShutdown", ProxyShutdownEvent())
        created.handle("onProxyShutdown", ProxyShutdownEvent())
        assertEquals(listOf("stopped", "saved", "store closed"), events)
        assertEquals(listOf("Goodbye."), logged)
        assertThrows(IllegalStateException::class.java) { created.sculk }
    }

    private fun initialize(created: SculkVelocityPlugin) {
        plugin = created
        created.handle("onProxyInitialize", ProxyInitializeEvent())
    }

    // Velocity calls the private handlers of a plugin's main class by reflection too.
    private fun SculkVelocityPlugin.handle(name: String, event: Any) {
        val handler = SculkVelocityPlugin::class.java.getDeclaredMethod(name, event.javaClass)
        handler.isAccessible = true
        handler.invoke(this, event)
    }

    private inline fun <reified T : Any> fake(crossinline answer: (String) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> answer(method.name) } as T

    @Test
    fun `a start that fails at once with a coroutine of its own still running cancels that one and closes the plugin`() =
        assertCollectorCancelled(suspendFirst = false)

    @Test
    fun `a start that fails later with a coroutine of its own still running cancels that one and closes the plugin`() =
        assertCollectorCancelled(suspendFirst = true)

    private fun assertCollectorCancelled(suspendFirst: Boolean) {
        val collecting = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val created = Plugin {
            CoroutineScope(currentCoroutineContext()).launch {
                collecting.countDown()
                try {
                    awaitCancellation()
                } finally {
                    cancelled.countDown()
                }
            }
            if (suspendFirst) withAsync { delay(1.milliseconds) }
            collecting.await(10, TimeUnit.SECONDS)
            error("no database")
        }
        initialize(created)
        assertClosedOnce()
        assertTrue(cancelled.await(10, TimeUnit.SECONDS))
        assertThrows(IllegalStateException::class.java) { created.sculk }
    }
}
