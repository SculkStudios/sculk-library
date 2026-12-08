package studio.sculk.web

import studio.sculk.annotation.SculkExperimental
import studio.sculk.time.SculkClock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Bounds on one request. A body above [maxBodyBytes] gets 413 and is not read further; a request
 * whose body read and handler together take longer than [requestTimeout] gets 503 and its handler
 * is cancelled; a connection idle for [idleTimeout] is closed by the engine. A request target longer
 * than [maxTargetLength] characters gets 414. At most [maxConcurrentRequests] requests read their
 * body and run their handler at once, so buffered bodies stay bounded however many clients connect;
 * one more gets 503 with `Retry-After` before its body is read.
 */
@SculkExperimental
public class WebLimits(
    public val maxBodyBytes: Long = 1024 * 1024,
    public val requestTimeout: Duration = 30.seconds,
    public val idleTimeout: Duration = 45.seconds,
    public val maxTargetLength: Int = 4096,
    public val maxConcurrentRequests: Int = 64,
) {
    init {
        require(maxConcurrentRequests >= 1) { "maxConcurrentRequests is at least 1, not $maxConcurrentRequests." }
        require(maxBodyBytes >= 0) { "maxBodyBytes is zero or more, not $maxBodyBytes." }
        require(requestTimeout.isPositive() && requestTimeout.isFinite()) { "requestTimeout is positive and finite, not $requestTimeout." }
        require(idleTimeout >= 1.seconds && idleTimeout.isFinite()) { "idleTimeout is at least a second and finite, not $idleTimeout." }
        require(maxTargetLength in MIN_TARGET..MAX_TARGET) {
            "maxTargetLength is between $MIN_TARGET and $MAX_TARGET, not $maxTargetLength."
        }
    }

    override fun toString(): String = "WebLimits(body=$maxBodyBytes, request=$requestTimeout, idle=$idleTimeout)"

    private companion object {
        private const val MIN_TARGET = 256
        private const val MAX_TARGET = 65_536
    }
}

/** The health endpoint at [path], optionally behind [auth]. See [WebServer.addHealthCheck]. */
@SculkExperimental
public class WebHealth(public val path: String = "/health", public val auth: WebAuth? = null) {
    init {
        require(path.startsWith('/') && path.length > 1 && !path.endsWith('/')) {
            "A health path starts and does not end with '/', not '$path'."
        }
    }
}

/**
 * Where and how a server listens.
 *
 * [host] defaults to the loopback address, reachable only from this machine; bind `0.0.0.0` (or a
 * public address) deliberately, and prefer a reverse proxy with TLS in front. [port] 0 picks a free
 * port, which [WebServer.port] reports. [basePath] is the prefix a reverse proxy forwards with, as
 * `/sculk` for `https://example.com/sculk/...`; requests outside it get 404 and routes are written
 * without it.
 *
 * Forwarded headers are ignored unless the connection comes from an address in [trustedProxies]
 * (exact IP strings); then the client address is the right-most `X-Forwarded-For` entry that is not
 * itself a trusted proxy. Rate limits count by that address, so trusting a proxy that does not set
 * the header lets every client share one bucket, and trusting a client lets it pick its address.
 *
 * [rateLimit] applies to every request, the health endpoint included. [health] null removes the
 * health endpoint. Anything malformed throws [IllegalArgumentException].
 */
@SculkExperimental
public class WebSettings(
    public val port: Int,
    public val host: String = LOOPBACK,
    public val basePath: String = "",
    public val trustedProxies: Set<String> = emptySet(),
    public val limits: WebLimits = WebLimits(),
    public val rateLimit: RequestLimit? = null,
    public val health: WebHealth? = WebHealth(),
    public val clock: SculkClock = SculkClock.SYSTEM,
) {
    init {
        require(port in 0..MAX_PORT) { "A port is between 0 and $MAX_PORT, not $port." }
        require(host.isNotBlank() && host.none(Char::isWhitespace)) { "'$host' is not a host to bind." }
        require(basePath.isEmpty() || (basePath.startsWith('/') && !basePath.endsWith('/') && "//" !in basePath)) {
            "A base path is empty or starts and does not end with '/', not '$basePath'."
        }
    }

    override fun toString(): String = "WebSettings($host:$port$basePath)"

    @SculkExperimental
    public companion object {
        public const val LOOPBACK: String = "127.0.0.1"
        private const val MAX_PORT = 65_535
    }
}
