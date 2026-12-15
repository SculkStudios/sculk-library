package studio.sculk.web

import kotlinx.coroutines.future.future
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import java.util.concurrent.CompletableFuture

/**
 * An embedded HTTP server for what a plugin exposes to the outside: a resource pack, webhook
 * receivers, health and metrics. Not a dashboard framework: anything a player does belongs in game.
 *
 * Security defaults: it binds the loopback address unless told otherwise, forwarded headers are
 * ignored unless the peer is a trusted proxy, bodies and request times are bounded, file serving
 * cannot leave its root or list a directory, every response carries `X-Content-Type-Options:
 * nosniff`, and a handler that throws answers 500 with no detail while the error goes to the
 * scope's failure handler, the plugin log.
 *
 * Threading: handlers run on an I/O thread, never a game thread, with the scope's execution in
 * their context, so blocking I/O is allowed and `withGlobal`, `withRegion` and `withEntity` reach
 * the world. Every member may be called from any thread.
 *
 * The server belongs to the scope it was opened in and stops when that scope closes, at the latest
 * when the plugin disables; [close] stops it earlier. Stopping frees the port before it returns.
 */
@SculkExperimental
public interface WebServer : SculkHandle {
    /** The engine's name. */
    public val engine: String

    public val host: String

    /** The port bound, the chosen one when the settings asked for port 0. */
    public val port: Int

    /** `http://host:port` and the base path, for messages and for this machine's own clients. */
    public val url: String

    public val isClosed: Boolean

    /**
     * Adds a check named [name] (1 to 64 of `a-z`, `0-9`, `_`, `.`, `-`) to the health endpoint, which
     * answers 200 with `{"status":"up",...}` when every check succeeds and 503 when any fails, throws
     * or takes longer than five seconds. Only names and up or down are shown, never a failure's
     * message. A second check with the same name throws [IllegalStateException]. Closing the
     * returned handle removes the check. Concurrent health requests share one run, even if the
     * first caller disconnects. A timed-out check stays down until its worker finishes.
     */
    public fun addHealthCheck(name: String, check: suspend () -> SculkResult<Unit>): SculkHandle

    @SculkExperimental
    public companion object {
        /**
         * Serves [routes] on [engine] with [settings], owned by [scope]: the server stops when the scope closes at the
         * latest, or earlier with [close]. Fails with
         * [WebFailure.PortInUse] or [WebFailure.CannotBind]. A closed [scope] is a bug and throws
         * [IllegalStateException]. A handler or health check that throws is answered 500 or down and
         * reported to [onFailure] as [SculkFailure.OperationFailed], by default the scope's
         * [SculkScope.failures].
         */
        public suspend fun open(
            scope: SculkScope,
            settings: WebSettings,
            routes: Routes,
            engine: WebEngine,
            onFailure: FailureReporter = scope.failures,
        ): SculkResult<WebServer> {
            check(!scope.isClosed) { "Scope '${scope.name}' is closed; a server opened in it would never stop." }
            val dispatcher = WebDispatcher(settings, routes, onFailure, scope.execution)
            return when (val started = engine.start(settings, dispatcher)) {
                is SculkFailure -> started

                is SculkResult.Success -> {
                    val server = RunningServer(engine.name, settings, started.value, dispatcher)
                    scope.resources.own(server)
                    SculkResult.success(server)
                }
            }
        }

        /** [open] for Java: runs in [scope] and completes the future with the server or why it could not start. */
        @JvmStatic
        @JvmOverloads
        public fun openAsync(
            scope: SculkScope,
            settings: WebSettings,
            routes: Routes,
            engine: WebEngine,
            onFailure: FailureReporter = scope.failures,
        ): CompletableFuture<SculkResult<WebServer>> = scope.future { open(scope, settings, routes, engine, onFailure) }
    }
}

private class RunningServer(
    override val engine: String,
    private val settings: WebSettings,
    private val running: RunningEngine,
    private val dispatcher: WebDispatcher,
) : WebServer {
    @Volatile
    override var isClosed: Boolean = false
        private set

    override val host: String get() = settings.host
    override val port: Int get() = running.port

    override val url: String
        get() {
            val shown = if (':' in settings.host) "[${settings.host}]" else settings.host
            return "http://$shown:$port${settings.basePath}"
        }

    override fun addHealthCheck(name: String, check: suspend () -> SculkResult<Unit>): SculkHandle = dispatcher.addHealthCheck(name, check)

    override fun close() {
        synchronized(this) {
            if (isClosed) return
            isClosed = true
        }
        dispatcher.stopHealthChecks()
        running.close()
    }

    override fun toString(): String = "WebServer($engine at $url)"
}
