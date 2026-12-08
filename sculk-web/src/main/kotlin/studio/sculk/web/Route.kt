package studio.sculk.web

import studio.sculk.annotation.SculkExperimental

/**
 * One route as data: a [method], a [pattern], the typed [params] the pattern names, and a [handler].
 *
 * A pattern starts with `/` and holds literal segments, `{name}` parameters and, last, at most one
 * `{name...}` rest parameter ([PathParam.path]). Every name in the pattern has exactly one
 * parameter in [params] and every parameter appears in the pattern. Literal segments are letters,
 * digits and `-._~!$&'()*+,;=:@`, and compare with the request's decoded segments exactly; a
 * trailing slash is its own path. Where several routes fit a path, literal segments win over
 * parameters and parameters over a rest, segment by segment from the left.
 *
 * [handler] runs off every game thread, as [WebServer] describes. [auth], [rateLimit] and [maxBodyBytes]
 * apply to this route only; [rateLimit] adds to the server's own, and [maxBodyBytes], when set,
 * replaces the server's body limit. Anything malformed throws [IllegalArgumentException].
 */
@SculkExperimental
public class Route(
    public val method: HttpMethod,
    public val pattern: String,
    public val params: List<PathParam<*>> = emptyList(),
    public val auth: WebAuth? = null,
    public val rateLimit: RequestLimit? = null,
    public val maxBodyBytes: Long? = null,
    public val handler: suspend (request: WebRequest) -> WebResponse,
) {
    internal val segments: List<Segment> = parse()

    init {
        require(method != HttpMethod.HEAD) { "HEAD is answered by the GET route of the same path; register GET." }
        require(maxBodyBytes == null || maxBodyBytes >= 0) { "maxBodyBytes is zero or more, not $maxBodyBytes." }
    }

    internal sealed interface Segment {
        val rank: Int

        data class Literal(val text: String) : Segment {
            override val rank: Int get() = 0
        }

        data class Param(val param: PathParam<*>) : Segment {
            override val rank: Int get() = 1
        }

        data class Rest(val param: PathParam<*>) : Segment {
            override val rank: Int get() = 2
        }
    }

    /** The pattern with parameter names blanked, so two routes that always fit the same paths share it. */
    internal val shape: String = segments.joinToString("/", prefix = "/") {
        when (it) {
            is Segment.Literal -> it.text
            is Segment.Param -> "{}"
            is Segment.Rest -> "{...}"
        }
    }

    private fun parse(): List<Segment> {
        require(pattern.startsWith('/')) { "A route pattern starts with '/', not '$pattern'." }
        val byName = params.associateBy { it.name }
        require(byName.size == params.size) { "Route $pattern names a parameter twice." }
        if (pattern == "/") {
            require(params.isEmpty()) { "Route / has no parameters." }
            return emptyList()
        }
        val raw = pattern.substring(1).split('/')
        val used = HashSet<String>()
        val segments = raw.mapIndexed { index, part ->
            when {
                part.startsWith('{') && part.endsWith("...}") -> {
                    require(index == raw.lastIndex) { "The rest parameter $part ends route $pattern." }
                    Segment.Rest(declared(part.substring(1, part.length - 4), byName, used, rest = true))
                }

                part.startsWith('{') && part.endsWith('}') ->
                    Segment.Param(declared(part.substring(1, part.length - 1), byName, used, rest = false))

                else -> {
                    require(LITERAL.matches(part)) { "'$part' in route $pattern is not a literal segment." }
                    Segment.Literal(part)
                }
            }
        }
        val unused = byName.keys - used
        require(unused.isEmpty()) { "Route $pattern does not name parameters $unused." }
        return segments
    }

    private fun declared(name: String, byName: Map<String, PathParam<*>>, used: MutableSet<String>, rest: Boolean): PathParam<*> {
        val param = requireNotNull(byName[name]) { "Route $pattern names {$name} without a PathParam for it." }
        require(used.add(name)) { "Route $pattern names {$name} twice." }
        require(param.isRest == rest) {
            if (rest) "{$name...} in route $pattern takes PathParam.path." else "PathParam.path $name is written {$name...} in $pattern."
        }
        return param
    }

    override fun toString(): String = "Route($method $pattern)"

    private companion object {
        private val LITERAL = Regex("""[A-Za-z0-9._~!$&'()*+,;=:@-]+""")
    }
}

/**
 * The routes a server answers, fixed when it starts. Two routes with the same method and shape
 * throw [IllegalArgumentException].
 *
 * ```kotlin
 * val pack = PathParam.string("pack")
 * val routes = Routes.build {
 *     get("/packs/{pack}", pack) { request -> packs.serve(request.param(pack)) }
 *     post("/hooks/store", auth = WebAuth.hmacSha256("X-Signature", secret)) { request -> store.accept(request.bodyText()) }
 * }
 * ```
 */
@SculkExperimental
public class Routes private constructor(public val all: List<Route>) {
    init {
        val seen = HashSet<String>()
        for (route in all) require(seen.add("${route.method} ${route.shape}")) { "Two ${route.method} routes fit ${route.shape}." }
    }

    /** These routes and [other]'s together. */
    public fun plus(other: Routes): Routes = Routes(all + other.all)

    override fun toString(): String = "Routes(${all.size})"

    /** Collects routes; the methods add one route each and take the arguments of [Route]. */
    @SculkExperimental
    public class Builder internal constructor() {
        private val routes = ArrayList<Route>()

        /** Adds [route] as built. */
        public fun route(route: Route) {
            routes += route
        }

        /** Adds a `GET` route. */
        public fun get(
            pattern: String,
            vararg params: PathParam<*>,
            auth: WebAuth? = null,
            rateLimit: RequestLimit? = null,
            handler: suspend (request: WebRequest) -> WebResponse,
        ) {
            routes += Route(HttpMethod.GET, pattern, params.toList(), auth, rateLimit, null, handler)
        }

        /** Adds a `POST` route. */
        public fun post(
            pattern: String,
            vararg params: PathParam<*>,
            auth: WebAuth? = null,
            rateLimit: RequestLimit? = null,
            maxBodyBytes: Long? = null,
            handler: suspend (request: WebRequest) -> WebResponse,
        ) {
            routes += Route(HttpMethod.POST, pattern, params.toList(), auth, rateLimit, maxBodyBytes, handler)
        }

        /** Adds a `PUT` route. */
        public fun put(
            pattern: String,
            vararg params: PathParam<*>,
            auth: WebAuth? = null,
            rateLimit: RequestLimit? = null,
            maxBodyBytes: Long? = null,
            handler: suspend (request: WebRequest) -> WebResponse,
        ) {
            routes += Route(HttpMethod.PUT, pattern, params.toList(), auth, rateLimit, maxBodyBytes, handler)
        }

        /** Adds a `DELETE` route. */
        public fun delete(
            pattern: String,
            vararg params: PathParam<*>,
            auth: WebAuth? = null,
            rateLimit: RequestLimit? = null,
            handler: suspend (request: WebRequest) -> WebResponse,
        ) {
            routes += Route(HttpMethod.DELETE, pattern, params.toList(), auth, rateLimit, null, handler)
        }

        /**
         * Serves the regular files under [root] at `[prefix]/<path>`: never a directory, never a
         * listing, never a path that leaves [root] (see [SafePath] and [FileRoot]). Anything else is 404.
         */
        public fun files(prefix: String, root: FileRoot, auth: WebAuth? = null, rateLimit: RequestLimit? = null) {
            require(prefix.startsWith('/') && !prefix.endsWith('/')) { "A file prefix starts and does not end with '/', not '$prefix'." }
            val path = PathParam.path("path")
            routes += Route(HttpMethod.GET, "$prefix/{path...}", listOf(path), auth, rateLimit, null) { request ->
                val file = root.find(request.param(path))
                if (file == null) WebResponse.text("Not Found", 404) else WebResponse.file(file)
            }
        }

        internal fun build(): Routes = Routes(routes.toList())
    }

    @SculkExperimental
    public companion object {
        public val NONE: Routes = Routes(emptyList())

        /** [routes] as a set; two routes of one method and shape throw. */
        public fun of(routes: List<Route>): Routes = Routes(routes.toList())

        /** The routes [block] adds; two routes of one method and shape throw. */
        public fun build(block: Builder.() -> Unit): Routes = Builder().apply(block).build()
    }
}
