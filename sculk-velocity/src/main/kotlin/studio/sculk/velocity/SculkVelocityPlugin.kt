package studio.sculk.velocity

import com.velocitypowered.api.event.PostOrder
import com.velocitypowered.api.event.Subscribe
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent
import com.velocitypowered.api.plugin.PluginContainer
import com.velocitypowered.api.proxy.ProxyServer
import kotlinx.coroutines.CoroutineStart
import org.slf4j.Logger
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.runtime.startFailed
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/**
 * A Velocity plugin managed by Sculk. Velocity constructs the main class through Guice, so the
 * subclass declares one `@Inject` constructor and passes its arguments up:
 *
 * ```kotlin
 * class MyPlugin @Inject constructor(proxy: ProxyServer, logger: Logger, @DataDirectory dataDirectory: Path, container: PluginContainer) :
 *     SculkVelocityPlugin(proxy, logger, dataDirectory, container) {
 *     override suspend fun start() { ... }
 * }
 * ```
 *
 * [start] runs during `ProxyInitializeEvent`, synchronously until its first suspension. [stop]
 * runs during `ProxyShutdownEvent`, before the runtime closes and while executors still accept work.
 *
 * If [start] throws anything, a timeout or an [Error] such as a missing class included, the failure
 * is logged once, [stop] runs and the runtime closes, removing everything the plugin registered
 * through Sculk. Velocity cannot disable a plugin, so it stays loaded but inactive until the proxy
 * restarts, rather than running half-initialised.
 * A deliberate refusal, [studio.sculk.runtime.refuseStart] or a failed `getOrThrow()`, is logged as one
 * line without a stack trace; anything else with its full stack trace.
 */
@SculkStable
public abstract class SculkVelocityPlugin(
    protected val proxy: ProxyServer,
    protected val logger: Logger,
    protected val dataDirectory: Path,
    protected val container: PluginContainer,
) {
    @Volatile
    private var runtime: VelocityRuntime? = null
    private val stopping = AtomicBoolean()

    /** The runtime; available from [start] until [stop] has returned and the runtime has closed. */
    public val sculk: VelocityRuntime get() = checkNotNull(runtime) { "${container.description.id} has no Sculk runtime." }

    /** Registers the plugin's commands, listeners and tasks. */
    protected abstract suspend fun start()

    /** Must not suspend: shutdown continues as soon as it returns. */
    protected open fun stop() {}

    // Velocity finds a handler by its event parameter, which the body does not need.
    @Subscribe(order = PostOrder.FIRST)
    private fun onProxyInitialize(@Suppress("UNUSED_PARAMETER") event: ProxyInitializeEvent) {
        val created = SculkVelocity.attach(proxy, container, logger)
        runtime = created
        created.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                start()
            } catch (cancelled: CancellationException) {
                // A closed scope means the proxy is already shutting down; anything else is a failed start.
                if (created.scope.isClosed) throw cancelled
                fail(created, cancelled)
            } catch (failure: Throwable) {
                // An Error too: a missing class must not leave the plugin running half started. Within the coroutine:
                // one that start() left running below it would keep it from ever completing.
                fail(created, failure)
            }
        }
    }

    @OptIn(SculkExperimental::class)
    private fun fail(created: VelocityRuntime, failure: Throwable) {
        created.log.startFailed(container.description.id, "Its Sculk runtime is closed until the proxy restarts.", failure)
        try {
            shutDown(created)
        } catch (stopping: Throwable) {
            created.log.error("${container.description.id} failed to stop after its failed start.", stopping)
        }
    }

    // Velocity finds a handler by its event parameter, which the body does not need.
    @Subscribe(order = PostOrder.LAST)
    private fun onProxyShutdown(@Suppress("UNUSED_PARAMETER") event: ProxyShutdownEvent) {
        runtime?.let { shutDown(it) }
    }

    // A failed start and proxy shutdown can race; whichever comes first stops and closes the runtime, once.
    private fun shutDown(current: VelocityRuntime) {
        if (!stopping.compareAndSet(false, true)) return
        try {
            stop()
        } finally {
            current.close()
            runtime = null
        }
    }
}
