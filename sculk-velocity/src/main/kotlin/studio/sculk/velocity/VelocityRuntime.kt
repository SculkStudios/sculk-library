package studio.sculk.velocity

import com.velocitypowered.api.event.EventHandler
import com.velocitypowered.api.event.proxy.ListenerBoundEvent
import com.velocitypowered.api.network.ListenerType
import com.velocitypowered.api.plugin.PluginContainer
import com.velocitypowered.api.proxy.ProxyServer
import org.slf4j.Logger
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.capability.Capabilities
import studio.sculk.diagnostics.DiagnosticReport
import studio.sculk.diagnostics.HandlerSnapshot
import studio.sculk.lifecycle.LifecyclePhase
import studio.sculk.runtime.AbstractSculkRuntime
import studio.sculk.runtime.PlatformInfo
import studio.sculk.runtime.SculkLog
import studio.sculk.runtime.SculkRuntime

/**
 * The runtime for one Velocity plugin. Create it with [SculkVelocity.attach] in
 * `ProxyInitializeEvent`, or extend [SculkVelocityPlugin]; close it in `ProxyShutdownEvent`, while
 * Velocity's executors are still running.
 */
@SculkStable
public class VelocityRuntime internal constructor(
    public val proxy: ProxyServer,
    public val container: PluginContainer,
    private val executor: VelocityExecutor,
    log: SculkLog,
    developmentMode: Boolean,
) : AbstractSculkRuntime(
    container.description.id,
    PlatformInfo(PlatformInfo.Kind.VELOCITY, "${proxy.version.name} ${proxy.version.version}", null),
    executor,
    log,
    developmentMode,
) {
    private val eventsDelegate = lazy { VelocityEvents(this) }

    /** Velocity events through Sculk's listen, observe and await handlers, owned by the plugin scope. */
    public val events: VelocityEvents by eventsDelegate

    @SculkExperimental
    override fun handlers(): List<HandlerSnapshot> = if (eventsDelegate.isInitialized()) events.handlers() else emptyList()

    /** Permission descriptors this plugin's checks resolve against, removed when the plugin scope closes. */
    public val permissions: VelocityPermissions by lazy { VelocityPermissions(this) }

    /** Plugin messaging with the proxy's backends; the channels this plugin opens close with its scope. */
    @SculkExperimental
    public val messaging: VelocityMessaging by lazy { VelocityMessaging(this) }

    internal fun begin() {
        lifecycle.advance(LifecyclePhase.CONFIGURE)
        lifecycle.advance(LifecyclePhase.LOAD)
        lifecycle.advance(LifecyclePhase.START)
        resolveCapabilities(Capabilities.NONE)
        readyWhenListening()
    }

    /**
     * Enters READY when the proxy starts accepting players, after every plugin's initialisation,
     * as Paper's first tick does for a server. The handler belongs to the plugin scope, so a plugin
     * reloaded on a running proxy leaves no handler holding its runtime behind.
     */
    private fun readyWhenListening() {
        val plugin = container.instance.orElseThrow { IllegalStateException("${container.description.id} has no instance yet.") }
        val handler = EventHandler<ListenerBoundEvent> { event ->
            if (event.listenerType == ListenerType.MINECRAFT && !lifecycle.hasReached(LifecyclePhase.READY)) {
                lifecycle.advance(LifecyclePhase.READY)
            }
        }
        proxy.eventManager.register(plugin, ListenerBoundEvent::class.java, handler)
        scope.resources.own(SculkHandle.once { proxy.eventManager.unregister(plugin, handler) })
    }

    override fun DiagnosticReport.Builder.platformSections() {
        section("Velocity") {
            entry("Live tasks", executor.liveTaskCount)
            entry("Players", proxy.playerCount)
            entry("Servers", proxy.allServers.size)
        }
    }

    override fun afterClose() {
        executor.shutdown()
    }
}

/** Entry points for Velocity plugins that keep their own main class. */
@SculkStable
public object SculkVelocity {
    /** System property that turns development checks on: `-Dsculk.development=true`. */
    public const val DEVELOPMENT_PROPERTY: String = SculkRuntime.DEVELOPMENT_PROPERTY

    /**
     * Creates the runtime. Call from `ProxyInitializeEvent`, so READY follows when the proxy starts
     * listening; close it in `ProxyShutdownEvent`.
     */
    public fun attach(
        proxy: ProxyServer,
        container: PluginContainer,
        logger: Logger,
        developmentMode: Boolean = SculkRuntime.developmentModeByDefault(),
    ): VelocityRuntime {
        val runtime =
            VelocityRuntime(
                proxy,
                container,
                VelocityExecutor(proxy, container, recordSites = developmentMode),
                Slf4jLog(logger),
                developmentMode,
            )
        runtime.begin()
        return runtime
    }
}

private class Slf4jLog(private val logger: Logger) : SculkLog {
    override fun info(message: String) = logger.info(message)

    override fun warn(message: String, cause: Throwable?) = logger.warn(message, cause)

    override fun error(message: String, cause: Throwable?) = logger.error(message, cause)
}
