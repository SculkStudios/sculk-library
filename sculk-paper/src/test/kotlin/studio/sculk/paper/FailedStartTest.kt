package studio.sculk.paper

import io.papermc.paper.ServerBuildInfo
import io.papermc.paper.plugin.configuration.PluginMeta
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader
import io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler
import io.papermc.paper.threadedregions.scheduler.ScheduledTask
import net.kyori.adventure.key.Key
import org.bukkit.Bukkit
import org.bukkit.Server
import org.bukkit.UnsafeValues
import org.bukkit.event.Event
import org.bukkit.event.Listener
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.PluginDescriptionFile
import org.bukkit.plugin.PluginLoader
import org.bukkit.plugin.PluginManager
import org.bukkit.plugin.RegisteredListener
import org.bukkit.plugin.java.JavaPlugin
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.execution.delayTicks
import java.io.File
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.time.Instant
import java.util.Optional
import java.util.OptionalInt
import java.util.function.Consumer
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import java.util.regex.Pattern

/** What a Paper plugin whose start fails leaves behind, with a real `JavaPlugin` enabled as a server enables one. */
@Suppress("DEPRECATION") // JavaPlugin reads its library versions through UnsafeValues.
class FailedStartTest {
    private val events = mutableListOf<String>()
    private val logged = mutableListOf<LogRecord>()
    private val pending = mutableListOf<() -> Unit>()

    private val scheduler = fake(GlobalRegionScheduler::class.java) { method, args ->
        check(method == "runDelayed") { method }
        val task = fake(ScheduledTask::class.java) { _, _ -> null }

        @Suppress("UNCHECKED_CAST")
        pending += { (args[1] as Consumer<ScheduledTask>).accept(task) }
        task
    }
    private val manager = fake(PluginManager::class.java) { method, args ->
        if (method == "disablePlugin") (args[0] as StartingPlugin).isEnabled = false
        null
    }
    private val server = fake(Server::class.java) { method, _ ->
        when (method) {
            "getUnsafe" -> fake(UnsafeValues::class.java) { _, _ -> null }
            "getPluginManager" -> manager
            "getGlobalRegionScheduler" -> scheduler
            "isGlobalTickThread", "isPrimaryThread" -> true
            else -> null
        }
    }
    private val serverField = Bukkit::class.java.getDeclaredField("server").apply { isAccessible = true }
    private val before = serverField.get(null)

    init {
        // Bukkit.setServer asks for build information only a real server provides.
        serverField.set(null, server)
    }

    @AfterEach
    fun restore() = serverField.set(null, before)

    private val logger = Logger.getAnonymousLogger().apply {
        useParentHandlers = false
        addHandler(object : Handler() {
            override fun publish(record: LogRecord) {
                logged += record
            }

            override fun flush() = Unit

            override fun close() = Unit
        })
    }

    @Test
    fun `a start that meets a missing class disables the plugin and closes what it registered`() {
        val plugin = enable { throw NoClassDefFoundError("optional/Api") }
        assertDisabled(plugin)
    }

    @Test
    fun `a start that meets a missing class after it suspended disables the plugin on the next tick`() {
        val plugin = enable {
            delayTicks(1)
            throw NoClassDefFoundError("optional/Api")
        }
        assertTrue(plugin.isEnabled)
        tick()
        assertTrue(plugin.isEnabled, "the disable waits for a tick of its own")
        tick()
        assertDisabled(plugin)
    }

    private fun assertDisabled(plugin: StartingPlugin) {
        assertFalse(plugin.isEnabled)
        assertEquals(listOf("stopped", "listeners closed"), events)
        assertEquals(listOf("Optional failed to start. It will be disabled."), logged.map { it.message })
        assertTrue(logged.single().thrown is NoClassDefFoundError)
    }

    private fun tick() {
        val due = pending.toList()
        pending.clear()
        due.forEach { it() }
    }

    private fun enable(begin: suspend (PaperRuntime) -> Unit): StartingPlugin {
        val type = TestPluginLoader(server, logger).loadClass(UnderTest::class.java.name)
        val plugin = type.getDeclaredConstructor().newInstance() as StartingPlugin
        plugin.begin = {
            it.scope.resources.onClose { events += "listeners closed" }
            begin(it)
        }
        plugin.stopped = { events += "stopped" }
        plugin.isEnabled = true
        return plugin
    }
}

/** What the test sees of the plugin: loaded by the test's own loader, where the plugin class is not. */
abstract class StartingPlugin : SculkPaperPlugin() {
    var begin: suspend (PaperRuntime) -> Unit = {}
    var stopped: () -> Unit = {}

    override suspend fun start() = begin(sculk)

    override fun stop() = stopped()
}

/** The plugin's main class, which a [TestPluginLoader] defines itself. */
class UnderTest : StartingPlugin()

/**
 * Creates [UnderTest] the way Paper creates a plugin. The class needs a loader of its own: `JavaPlugin` refuses any
 * other, and a runtime shuts down the coroutine threads of the loader its plugin came from.
 */
private class TestPluginLoader(private val server: Server, private val logger: Logger) :
    ClassLoader(UnderTest::class.java.classLoader),
    ConfiguredPluginClassLoader {
    private val description = PluginDescriptionFile("Optional", "1.0", UnderTest::class.java.name)
    private var plugin: JavaPlugin? = null

    override fun loadClass(name: String, resolve: Boolean): Class<*> {
        if (name != UnderTest::class.java.name) return super.loadClass(name, resolve)
        val bytes = checkNotNull(parent.getResourceAsStream("${name.replace('.', '/')}.class")).use { it.readBytes() }
        return findLoadedClass(name) ?: defineClass(name, bytes, 0, bytes.size)
    }

    override fun loadClass(name: String, resolve: Boolean, checkGlobal: Boolean, checkLibraries: Boolean): Class<*> =
        loadClass(name, resolve)

    override fun init(plugin: JavaPlugin) {
        this.plugin = plugin
        plugin.init(server, description, File("unused"), File("unused.jar"), this, description, logger)
    }

    override fun getConfiguration(): PluginMeta = description

    override fun getPlugin(): JavaPlugin? = plugin

    override fun getGroup(): PluginClassLoaderGroup? = null

    override fun close() = Unit
}

/** Found through `META-INF/services` by `JavaPlugin`, which needs one to initialise and never calls it. */
@Suppress("DEPRECATION")
class TestPluginLoaderService : PluginLoader {
    override fun loadPlugin(file: File): Plugin = throw UnsupportedOperationException()

    override fun getPluginDescription(file: File): PluginDescriptionFile = throw UnsupportedOperationException()

    override fun getPluginFileFilters(): Array<Pattern> = throw UnsupportedOperationException()

    override fun createRegisteredListeners(listener: Listener, plugin: Plugin): Map<Class<out Event>, Set<RegisteredListener>> =
        throw UnsupportedOperationException()

    override fun enablePlugin(plugin: Plugin) = throw UnsupportedOperationException()

    override fun disablePlugin(plugin: Plugin) = throw UnsupportedOperationException()
}

/** Found by Paper's API through `META-INF/services`, as the server's own is. */
class TestBuildInfo : ServerBuildInfo {
    override fun brandId(): Key = ServerBuildInfo.BRAND_PAPER_ID

    override fun isBrandCompatible(brandId: Key): Boolean = brandId == ServerBuildInfo.BRAND_PAPER_ID

    override fun brandName(): String = "Paper"

    override fun minecraftVersionId(): String = "1.21.4"

    override fun minecraftVersionName(): String = "1.21.4"

    override fun buildNumber(): OptionalInt = OptionalInt.empty()

    override fun buildTime(): Instant = Instant.EPOCH

    override fun gitBranch(): Optional<String> = Optional.empty()

    override fun gitCommit(): Optional<String> = Optional.empty()

    override fun asString(representation: ServerBuildInfo.StringRepresentation): String = "Paper test"
}

private fun <T> fake(type: Class<T>, answer: (String, Array<Any?>) -> Any?): T {
    val handler = InvocationHandler { self, method, args ->
        when (method.name) {
            "equals" -> self === args[0]
            "hashCode" -> System.identityHashCode(self)
            "toString" -> "fake ${type.simpleName}"
            else -> answer(method.name, args ?: emptyArray())
        }
    }
    return type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type), handler))
}
