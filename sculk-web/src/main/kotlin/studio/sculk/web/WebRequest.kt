package studio.sculk.web

import studio.sculk.annotation.SculkExperimental

/**
 * A request that matched a route, passed its rate limit and its auth, and whose body was read
 * within the route's limit. Immutable; safe to read from any thread.
 */
@SculkExperimental
public class WebRequest internal constructor(
    public val method: HttpMethod,
    /** The path below the server's base path, percent-decoded once, starting with `/`. */
    public val path: String,
    public val headers: WebHeaders,
    /** The client's address: the connection's peer, or the forwarded client when it came through a trusted proxy. */
    public val clientAddress: String,
    public val route: Route,
    private val query: Map<String, List<String>>,
    private val values: Map<PathParam<*>, Any>,
    internal val rawBody: ByteArray,
) {
    /** The value of [param], one of [route]'s parameters; any other is a bug and throws [IllegalArgumentException]. */
    public fun <T : Any> param(param: PathParam<T>): T {
        val value = requireNotNull(values[param]) { "Route ${route.pattern} has no parameter $param." }
        // The value was produced by this parameter's own parser when the route matched.
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    /** The first value of query parameter [name], decoded, or null. */
    public fun query(name: String): String? = query[name]?.firstOrNull()

    /** Every value of query parameter [name], decoded, in order. */
    public fun queryAll(name: String): List<String> = query[name].orEmpty()

    /** The first value of header [name], or null. */
    public fun header(name: String): String? = headers.first(name)

    /** A copy of the body; empty for `GET`, `HEAD` and `OPTIONS`. */
    public fun body(): ByteArray = rawBody.copyOf()

    /** The body as UTF-8, malformed bytes replaced. */
    public fun bodyText(): String = String(rawBody, Charsets.UTF_8)

    public val bodySize: Int get() = rawBody.size

    override fun toString(): String = "WebRequest($method $path from $clientAddress)"
}
