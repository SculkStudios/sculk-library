package studio.sculk.web

import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/**
 * The HTTP engine under a [WebServer]: it owns the socket and the protocol, and hands every request
 * to a [WebDispatcher], which owns routing, limits, auth and the response. `sculk-web-ktor` is the
 * real one; `FakeWebEngine` in `sculk-testkit` dispatches in memory.
 */
@SculkExperimental
public interface WebEngine {
    /** A name for messages, such as `Ktor CIO`. */
    public val name: String

    /**
     * Listens on [settings]' host and port and passes each request to [dispatcher] until the
     * returned handle closes. Fails with [WebFailure.PortInUse] or [WebFailure.CannotBind]. The
     * engine closes idle connections after the settings' idle timeout and never answers a request
     * itself except for malformed HTTP.
     */
    public suspend fun start(settings: WebSettings, dispatcher: WebDispatcher): SculkResult<RunningEngine>
}

/** A started engine. [close] stops listening, ends open connections and returns once the port is free. */
@SculkExperimental
public interface RunningEngine : SculkHandle {
    /** The port actually bound, the chosen one when the settings asked for port 0. */
    public val port: Int
}

/** Reads a request body. */
@SculkExperimental
public fun interface WebBodySource {
    /** The whole body, or null as soon as it is known to exceed [limit] bytes, without reading the rest. */
    public suspend fun read(limit: Long): ByteArray?

    @SculkExperimental
    public companion object {
        public val EMPTY: WebBodySource = WebBodySource { ByteArray(0) }
    }
}

/**
 * A request as an engine received it: the method and request target exactly as on the wire
 * (path and query still percent-encoded), the headers, the peer's address, and the body unread.
 */
@SculkExperimental
public class IncomingRequest(
    public val method: String,
    public val target: String,
    public val headers: WebHeaders,
    public val remoteAddress: String,
    public val body: WebBodySource,
)
