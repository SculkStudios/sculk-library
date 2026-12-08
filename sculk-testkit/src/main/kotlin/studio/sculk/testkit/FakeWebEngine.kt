package studio.sculk.testkit

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.testing.Faults
import studio.sculk.web.IncomingRequest
import studio.sculk.web.RunningEngine
import studio.sculk.web.WebBody
import studio.sculk.web.WebBodySource
import studio.sculk.web.WebDispatcher
import studio.sculk.web.WebEngine
import studio.sculk.web.WebFailure
import studio.sculk.web.WebHeaders
import studio.sculk.web.WebSettings
import java.nio.file.Files

/**
 * A [WebEngine] with no socket: [call] hands a request straight to the server's dispatcher, so
 * routing, limits, auth, health and responses behave exactly as on the real engine.
 *
 * Ports listed in [occupiedPorts] fail to start with [WebFailure.PortInUse]; port 0 gets a port from
 * 49152 up. One engine runs one server at a time. The fake refuses what it cannot model or what no
 * real client could send: a call while no server runs, a method that is not an upper-case token, a
 * target that does not start with `/` or holds a space, control character, `#` or non-ASCII
 * character, and a malformed header. It has no connections, so the idle timeout does not apply.
 *
 * ```kotlin
 * val engine = FakeWebEngine()
 * val server = WebServer.open(scope, WebSettings(port = 0), routes, engine).getOrThrow()
 * val response = engine.call("GET", "/health")
 * ```
 */
@SculkExperimental
public class FakeWebEngine(public val occupiedPorts: Set<Int> = emptySet()) : WebEngine {
    override val name: String get() = "Fake"

    private var dispatcher: WebDispatcher? = null
    private var nextPort = FIRST_EPHEMERAL

    /**
     * Faults to inject. The one operation is `start`: [Faults.Kind.FAIL] makes the next server fail to
     * start with the failure given, such as `WebFailure.CannotBind`. The engine serves requests a test
     * itself sends with [call], so there is no traffic of the plugin's to lose or delay: it refuses
     * [Faults.Kind.TIME_OUT] and [Faults.Kind.DROP].
     */
    public val faults: Faults = Faults(
        "FakeWebEngine",
        mapOf(
            Faults.Kind.TIME_OUT to "it carries no traffic of the plugin's to delay; test a slow handler with WebLimits.requestTimeout",
            Faults.Kind.DROP to "it carries no traffic of the plugin's to lose",
        ),
    )

    /** Whether a server is running on this engine. */
    public val isRunning: Boolean get() = synchronized(this) { dispatcher != null }

    override suspend fun start(settings: WebSettings, dispatcher: WebDispatcher): SculkResult<RunningEngine> {
        synchronized(this) {
            check(this.dispatcher == null) { "This fake engine already runs a server; use one engine per server." }
            faults.take("start", setOf(Faults.Kind.FAIL))?.failure?.let { return it }
            if (settings.port in occupiedPorts) return WebFailure.PortInUse(settings.host, settings.port)
            val port = if (settings.port == 0) nextPort++ else settings.port
            this.dispatcher = dispatcher
            return SculkResult.success(Running(port, dispatcher))
        }
    }

    /**
     * Sends a request as a client at [remoteAddress] would and returns the response as the engine
     * would write it: `Content-Type` and `ETag` among the headers, and no body for `HEAD`. The
     * response's [studio.sculk.web.WebResponse.whenSent] actions have run when this returns.
     */
    public suspend fun call(
        method: String,
        target: String,
        headers: List<Pair<String, String>> = emptyList(),
        body: ByteArray = ByteArray(0),
        remoteAddress: String = "127.0.0.1",
    ): FakeWebResponse {
        require(METHOD.matches(method)) { "'$method' is not a method a client sends." }
        require(target.startsWith('/') && target.none { it.code <= 0x20 || it.code >= 0x7F || it == '#' }) {
            "'$target' is not a request target a client sends; percent-encode it."
        }
        headers.forEach { (name, value) -> WebHeaders.requireValid(name, value) }
        val dispatcher = synchronized(this) { dispatcher } ?: throw IllegalStateException("No server runs on this fake engine.")
        val copy = body.copyOf()
        val source = WebBodySource { limit -> if (copy.size > limit) null else copy }
        val response = dispatcher.dispatch(IncomingRequest(method, target, WebHeaders(headers), remoteAddress, source))
        val written = buildList {
            response.contentType?.let { add("Content-Type" to it) }
            response.etag?.let { add("ETag" to it) }
            addAll(response.headers)
        }
        val bytes = try {
            when (val content = response.body) {
                is WebBody.Empty -> ByteArray(0)
                is WebBody.Bytes -> content.bytes()
                is WebBody.File -> Files.readAllBytes(content.path)
            }
        } finally {
            response.sent()
        }
        return FakeWebResponse(response.status, written, if (method == "HEAD") ByteArray(0) else bytes)
    }

    /** A `GET` of [target]. */
    public suspend fun get(target: String, headers: List<Pair<String, String>> = emptyList()): FakeWebResponse =
        call("GET", target, headers)

    /** A `POST` of [body] as UTF-8 to [target]. */
    public suspend fun post(target: String, body: String, headers: List<Pair<String, String>> = emptyList()): FakeWebResponse =
        call("POST", target, headers, body.toByteArray(Charsets.UTF_8))

    private inner class Running(override val port: Int, private val served: WebDispatcher) : RunningEngine {
        override fun close() {
            synchronized(this@FakeWebEngine) { if (dispatcher === served) dispatcher = null }
        }
    }

    private companion object {
        private const val FIRST_EPHEMERAL = 49_152
        private val METHOD = Regex("[A-Z]{1,16}")
    }
}

/** A response as [FakeWebEngine.call] received it. */
@SculkExperimental
public class FakeWebResponse(public val status: Int, public val headers: List<Pair<String, String>>, private val body: ByteArray) {
    /** The first value of header [name], compared without case, or null. */
    public fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

    /** A copy of the body. */
    public fun body(): ByteArray = body.copyOf()

    /** The body as UTF-8. */
    public fun text(): String = String(body, Charsets.UTF_8)

    override fun toString(): String = "FakeWebResponse($status, ${body.size} bytes)"
}
