package studio.sculk.paper

import org.bukkit.plugin.Plugin
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import studio.sculk.capability.Capabilities
import studio.sculk.diagnostics.DiagnosticReport
import studio.sculk.diagnostics.HandlerSnapshot
import studio.sculk.event.SculkEvents
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.lifecycle.LifecyclePhase
import studio.sculk.messaging.PluginMessaging
import studio.sculk.runtime.AbstractSculkRuntime
import studio.sculk.runtime.PlatformInfo
import studio.sculk.runtime.SculkLog
import studio.sculk.runtime.SculkRuntime
import studio.sculk.runtime.startFailed
import java.util.logging.Level
import java.util.logging.Logger

/**
 * The runtime for one plugin on Paper, Folia or Canvas. Create it with [Sculk.attach] or extend
 * [SculkPaperPlugin]. It enters READY on the first server tick, after every plugin has enabled.
 */
@SculkStable
public class PaperRuntime internal constructor(
    public val plugin: Plugin,
    platform: PlatformInfo,
    private val executor: PaperExecutor,
    log: SculkLog,
    developmentMode: Boolean,
    private val extensions: List<PaperPlatformExtension>,
    private val extensionContext: PaperPlatformExtension.Context,
) : AbstractSculkRuntime(plugin.name, platform, executor, log, developmentMode) {
    private val eventsDelegate = lazy { PaperEvents(this) }

    /** Region sections are `2^regionShift` chunks wide; Folia's and Canvas's `grid-exponent`. */
    public val regionShift: Int get() = executor.regionShift

    /**
     * Paper events through Sculk's listen and observe handlers, owned by the plugin scope. Register concrete
     * event types, such as `PlayerJoinEvent`: Bukkit dispatches by the class that owns a handler list. On Folia
     * and Canvas events fire in parallel across regions, so state shared between handlers must be thread-safe.
     */
    public val events: SculkEvents by eventsDelegate

    /** Permission descriptors registered with Bukkit, removed when the plugin scope closes. */
    public val permissions: PaperPermissions by lazy { PaperPermissions(this) }

    /**
     * Plugin messaging with the proxy in front of this server; the channels this plugin opens close with its
     * scope. The proxy is reached through any online player, and what arrives on an open channel is delivered
     * whoever sent it, on the thread that handles that player's packets: Paper cannot tell the proxy from a
     * client on the same connection.
     */
    @SculkExperimental
    public val messaging: PluginMessaging by lazy { PaperMessaging(this) }

    /** Tracked hops to an entity's, a region's or the global thread for Sculk's own modules. */
    @SculkInternal
    public val ownerTasks: OwnerTasks by lazy {
        OwnerTasks(
            executor,
            log,
            plugin.name,
            closing = { lifecycle.phase?.isStartup == false },
            cleanup = executor::scheduleUntracked,
        )
    }

    /** Respawns and world changes on every platform, for Sculk's own modules. */
    @SculkInternal
    public val arrivals: PlayerArrivals by lazy { PlayerArrivals(events, platform.kind.isRegionized) { plugin.server.onlinePlayers } }

    /** The plugin's chunk tickets, counted across every Sculk module that keeps a chunk loaded. */
    @SculkInternal
    public val chunkTickets: PluginChunkTickets by lazy { PluginChunkTickets(plugin) }

    @SculkExperimental
    override fun handlers(): List<HandlerSnapshot> = if (eventsDelegate.isInitialized()) events.handlers() else emptyList()

    /**
     * Logs why the plugin did not start, as [startFailed] does, and disables it: at once on a thread
     * that owns [ExecutionContext.Global], otherwise on the next global tick. For plugins that call
     * [Sculk.attach] themselves; [SculkPaperPlugin] does this when its `start()` throws.
     */
    @SculkExperimental
    public fun failStart(failure: Throwable): Unit = failStart(failure, now = executor.owns(ExecutionContext.Global))

    @OptIn(SculkExperimental::class)
    internal fun failStart(failure: Throwable, now: Boolean) {
        log.startFailed(plugin.name, "It will be disabled.", failure)
        if (now) {
            plugin.server.pluginManager.disablePlugin(plugin)
            return
        }
        executor.schedule(
            ExecutionContext.Global,
            1,
            object : SculkExecutor.Work {
                override fun run() = plugin.server.pluginManager.disablePlugin(plugin)
            },
        )
    }

    internal fun begin() {
        lifecycle.advance(LifecyclePhase.CONFIGURE)
        lifecycle.advance(LifecyclePhase.LOAD)
        lifecycle.advance(LifecyclePhase.START)
        val capabilities = Capabilities.Builder()
        PaperCapabilities.resolve(capabilities)
        extensions.forEach { it.resolve(extensionContext, capabilities) }
        resolveCapabilities(capabilities.build())
        val ready = executor.schedule(
            ExecutionContext.Global,
            1,
            object : SculkExecutor.Work {
                override fun run() {
                    if (!lifecycle.hasReached(LifecyclePhase.READY)) lifecycle.advance(LifecyclePhase.READY)
                }
            },
        )
        scope.resources.own(SculkHandle { ready.close() })
    }

    override fun DiagnosticReport.Builder.platformSections() {
        section("Paper") {
            entry("Region shift", "$regionShift (${1 shl regionShift} chunks)")
            entry("Live tasks", executor.liveTaskCount)
            entry("Extensions", extensions.joinToString { it.id }.ifEmpty { "none" })
        }
    }

    override fun afterClose() {
        try {
            executor.shutdown()
        } finally {
            PluginCoroutines.release(plugin, log)
        }
    }
}

/** Entry points for plugins that keep their own `JavaPlugin` subclass. */
@SculkStable
public object Sculk {
    /** System property that turns development checks on for every plugin: `-Dsculk.development=true`. */
    public const val DEVELOPMENT_PROPERTY: String = SculkRuntime.DEVELOPMENT_PROPERTY

    /**
     * Creates the runtime for [plugin]. Call from `onEnable`, and close the returned runtime in
     * `onDisable`: Paper fires its disable event before `onDisable`, so the runtime cannot close
     * itself without pulling resources out from under the plugin's own shutdown code.
     */
    @JvmStatic
    @JvmOverloads
    public fun attach(
        plugin: Plugin,
        developmentMode: Boolean = developmentModeByDefault(),
        extensions: List<PaperPlatformExtension> = emptyList(),
    ): PaperRuntime {
        val log = PaperLog(plugin.logger)
        val detected = PaperPlatformDetector.detect(log)
        val context = PaperPlatformExtension.Context(plugin, detected.info, log, developmentMode)
        val executor =
            PaperExecutor(
                plugin,
                detected.info.kind.name.lowercase().replaceFirstChar(Char::uppercaseChar),
                detected.regionShift,
                recordSites = developmentMode,
            )
        return PaperRuntime(plugin, detected.info, executor, log, developmentMode, extensions, context).also(PaperRuntime::begin)
    }

    /** True when [DEVELOPMENT_PROPERTY] is `true`; the default for [attach] and [SculkPaperPlugin]. */
    @JvmStatic
    public fun developmentModeByDefault(): Boolean = SculkRuntime.developmentModeByDefault()
}

private class PaperLog(private val logger: Logger) : SculkLog {
    override fun info(message: String) = logger.info(message)

    override fun warn(message: String, cause: Throwable?) = logger.log(Level.WARNING, message, cause)

    override fun error(message: String, cause: Throwable?) = logger.log(Level.SEVERE, message, cause)
}
