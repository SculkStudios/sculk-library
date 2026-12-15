package studio.sculk.web

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkExecution
import studio.sculk.getOrElse
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.seconds

/**
 * Turns one [IncomingRequest] into a [WebResponse]: the server's rate limit, the base path, the
 * health endpoint, route matching (404, 405), the route's rate limit (429) and auth (401), the body
 * limit (413), the handler under the request timeout (503) with its failures answered 500, and
 * conditional `GET` (304). Engines call [dispatch] for every request and never route themselves.
 */
@SculkExperimental
public class WebDispatcher internal constructor(
    private val settings: WebSettings,
    routes: Routes,
    private val report: FailureReporter,
    private val execution: SculkExecution,
) {
    private val routes: List<Route> = routes.all.sortedWith { a, b -> compareShapes(a.segments, b.segments) }
    private val serverLimiter = settings.rateLimit?.let { RateLimiter(it, settings.clock) }
    private val routeLimiters: Map<Route, RateLimiter> = routes.all
        .mapNotNull { route -> route.rateLimit?.let { route to RateLimiter(it, settings.clock) } }
        .toMap()
    private val checks = ConcurrentHashMap<String, HealthCheck>()
    private val inFlight = AtomicInteger()
    private val healthWaiters = AtomicInteger()
    private val healthScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + execution)
    private var healthRun: Deferred<List<Pair<String, Boolean>>>? = null

    /**
     * The response to [request]. For a `HEAD` request the engine sends the status, the headers and the
     * body's length, and no body. The engine calls [WebResponse.sent] once it has written the
     * response or given up on it. Never throws but for cancellation.
     */
    public suspend fun dispatch(request: IncomingRequest): WebResponse = secure(respond(request))

    private suspend fun respond(incoming: IncomingRequest): WebResponse {
        val method = HttpMethod.of(incoming.method) ?: return problem(501, "Not Implemented")
        if (incoming.target.length > settings.limits.maxTargetLength) return problem(414, "URI Too Long")
        val target = Target.parse(incoming.target, settings.basePath) ?: return problem(400, "Bad Request")
        if (target == Target.OUTSIDE) return problem(404, "Not Found")
        val client = clientAddress(incoming)
        serverLimiter?.acquire(client)?.let { return tooMany(it) }

        val health = settings.health
        if (health != null && target.path == health.path && (method == HttpMethod.GET || method == HttpMethod.HEAD)) {
            return health(incoming, health, target, client)
        }

        val wanted = if (method == HttpMethod.HEAD) HttpMethod.GET else method
        var allowed: MutableSet<String>? = null
        for (route in routes) {
            val values = match(route, target.segments) ?: continue
            if (route.method != wanted) {
                allowed = (allowed ?: sortedSetOf()).apply {
                    add(route.method.name)
                    if (route.method == HttpMethod.GET) add(HttpMethod.HEAD.name)
                }
                continue
            }
            return serve(route, method, values, incoming, target, client)
        }
        return allowed?.let { problem(405, "Method Not Allowed").withHeader("Allow", it.joinToString(", ")) } ?: problem(404, "Not Found")
    }

    private suspend fun serve(
        route: Route,
        method: HttpMethod,
        values: Map<PathParam<*>, Any>,
        incoming: IncomingRequest,
        target: Target,
        client: String,
    ): WebResponse {
        routeLimiters[route]?.acquire(client)?.let { return tooMany(it) }
        val auth = route.auth
        val headless = WebRequest(method, target.path, incoming.headers, client, route, target.query, values, EMPTY)
        if (auth != null && !auth.needsBody && !auth.allows(headless)) return unauthorized(auth)
        if (inFlight.incrementAndGet() > settings.limits.maxConcurrentRequests) {
            inFlight.decrementAndGet()
            return problem(503, "Service Unavailable").withHeader("Retry-After", "1")
        }
        try {
            return handle(route, method, values, incoming, target, client, headless)
        } finally {
            inFlight.decrementAndGet()
        }
    }

    private suspend fun handle(
        route: Route,
        method: HttpMethod,
        values: Map<PathParam<*>, Any>,
        incoming: IncomingRequest,
        target: Target,
        client: String,
        headless: WebRequest,
    ): WebResponse {
        val auth = route.auth
        // Timed on the I/O dispatcher, so the limit is wall time even when the caller runs on virtual time, as in a test.
        // A response the handler produced but cancellation discards still releases what its whenSent holds.
        val produced = AtomicReference<WebResponse?>()
        val outcome = try {
            withContext(Dispatchers.IO + execution) {
                withTimeoutOrNull(settings.limits.requestTimeout) {
                    val request = if (method.hasBody) {
                        val limit = route.maxBodyBytes ?: settings.limits.maxBodyBytes
                        val body = incoming.body.read(limit) ?: return@withTimeoutOrNull problem(413, "Content Too Large")
                        WebRequest(method, target.path, incoming.headers, client, route, target.query, values, body)
                    } else {
                        headless
                    }
                    if (auth != null && auth.needsBody && !auth.allows(request)) return@withTimeoutOrNull unauthorized(auth)
                    run(route, request).also(produced::set)
                }
            }
        } catch (cancelled: CancellationException) {
            discard(produced.get())
            throw cancelled
        }
        if (outcome == null) {
            discard(produced.get())
            return problem(503, "Service Unavailable")
        }
        return conditional(method, incoming, outcome)
    }

    private fun discard(response: WebResponse?) {
        try {
            response?.sent()
        } catch (error: Exception) {
            if (error is InterruptedException) Thread.currentThread().interrupt()
            report.report(SculkFailure.OperationFailed("release a discarded web response", error))
        }
    }

    private suspend fun run(route: Route, request: WebRequest): WebResponse =
        SculkResult.catching("answer $request with the handler of $route") { route.handler(request) }.getOrElse { failure ->
            report.report(failure)
            problem(500, "Internal Server Error")
        }

    private suspend fun health(incoming: IncomingRequest, health: WebHealth, target: Target, client: String): WebResponse {
        val auth = health.auth
        if (auth != null) {
            val route = Route(HttpMethod.GET, health.path) { problem(500, "Internal Server Error") }
            val request = WebRequest(HttpMethod.GET, target.path, incoming.headers, client, route, target.query, emptyMap(), EMPTY)
            if (!auth.allows(request)) return unauthorized(auth)
        }
        val results = try {
            if (healthWaiters.incrementAndGet() > settings.limits.maxConcurrentRequests) {
                return problem(503, "Service Unavailable").withHeader("Retry-After", "1")
            }
            healthResults().await()
        } finally {
            healthWaiters.decrementAndGet()
        }
        val up = results.all { it.second }
        // Check names match CHECK_NAME, so they are valid JSON strings as they stand.
        val checks = results.joinToString(",") { (name, ok) -> "\"$name\":\"${state(ok)}\"" }
        val json = "{\"status\":\"${state(up)}\",\"checks\":{$checks}}"
        return WebResponse.json(json, if (up) 200 else 503).withHeader("Cache-Control", "no-store")
    }

    private fun state(up: Boolean): String = if (up) "up" else "down"

    // A caller leaving stops only its own wait. Overlapping callers share the entire run, never a completed one.
    private fun healthResults(): Deferred<List<Pair<String, Boolean>>> = synchronized(checks) {
        healthRun?.takeUnless { it.isCompleted } ?: healthScope.async {
            checks.entries.sortedBy { it.key }.map { (name, check) -> name to check.probe() }
        }.also { healthRun = it }
    }

    private inner class HealthCheck(private val name: String, private val check: suspend () -> SculkResult<Unit>) {
        private var worker: Job? = null

        suspend fun probe(): Boolean {
            // A check ignoring cancellation keeps its one worker, but cannot hold the timeout or start another.
            if (worker?.isCompleted == false) return false
            val running = healthScope.async(Dispatchers.IO) { check() }
            worker = running
            return try {
                withTimeoutOrNull(CHECK_TIMEOUT) { running.await() } is SculkResult.Success
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                report.report(SculkFailure.OperationFailed("run the health check '$name'", error))
                false
            } finally {
                running.cancel()
            }
        }
    }

    internal fun stopHealthChecks() {
        healthScope.cancel()
    }

    internal fun addHealthCheck(name: String, check: suspend () -> SculkResult<Unit>): SculkHandle {
        require(CHECK_NAME.matches(name)) { "A health check name is 1 to 64 of a-z, 0-9, '_', '.' or '-', not '$name'." }
        val registered = HealthCheck(name, check)
        check(checks.putIfAbsent(name, registered) == null) { "A health check named $name exists." }
        return SculkHandle.once { checks.remove(name, registered) }
    }

    private fun clientAddress(request: IncomingRequest): String {
        val trusted = settings.trustedProxies
        if (request.remoteAddress !in trusted) return request.remoteAddress
        val chain = request.headers.all("X-Forwarded-For").flatMap { it.split(',') }.map(String::trim).filter(String::isNotEmpty)
        return chain.lastOrNull { it !in trusted } ?: chain.firstOrNull() ?: request.remoteAddress
    }

    private fun conditional(method: HttpMethod, incoming: IncomingRequest, response: WebResponse): WebResponse {
        val etag = response.etag ?: return response
        if ((method != HttpMethod.GET && method != HttpMethod.HEAD) || response.status != 200) return response
        val ifNoneMatch = incoming.headers.first("If-None-Match") ?: return response
        return if (ETag.matches(ifNoneMatch, etag)) response.withoutBody(304) else response
    }

    private fun secure(response: WebResponse): WebResponse = if (response.headers.any {
            it.first.equals(NOSNIFF.first, ignoreCase = true)
        }
    ) {
        response
    } else {
        response.withHeader(NOSNIFF.first, NOSNIFF.second)
    }

    private fun unauthorized(auth: WebAuth): WebResponse =
        auth.challenge.fold(problem(401, "Unauthorized")) { response, (name, value) -> response.withHeader(name, value) }

    private fun tooMany(retryAfterSeconds: Long): WebResponse =
        problem(429, "Too Many Requests").withHeader("Retry-After", retryAfterSeconds.toString())

    /** A request target split into decoded path segments and query, below the base path. */
    private class Target(val path: String, val segments: List<String>, val query: Map<String, List<String>>) {
        companion object {
            val OUTSIDE = Target("", emptyList(), emptyMap())

            /** Null when malformed, [OUTSIDE] when not below [basePath]. */
            fun parse(target: String, basePath: String): Target? {
                if (!target.startsWith('/') || target.any { it.code <= 0x20 || it.code >= 0x7F || it == '#' }) return null
                val rawPath = target.substringBefore('?')
                val rawQuery = if ('?' in target) target.substringAfter('?') else ""
                val below = when {
                    basePath.isEmpty() -> rawPath
                    rawPath == basePath -> "/"
                    rawPath.startsWith("$basePath/") -> rawPath.substring(basePath.length)
                    else -> return OUTSIDE
                }
                val segments = if (below == "/") {
                    emptyList()
                } else {
                    below.substring(1).split('/').map { decode(it, plusIsSpace = false) ?: return null }
                }
                if (segments.any { segment -> segment.any { it.code < 0x20 || it.code == 0x7F } }) return null
                val query = LinkedHashMap<String, MutableList<String>>()
                if (rawQuery.isNotEmpty()) {
                    for (pair in rawQuery.split('&')) {
                        if (pair.isEmpty()) continue
                        val name = decode(pair.substringBefore('='), plusIsSpace = true) ?: return null
                        val value = decode(pair.substringAfter('=', ""), plusIsSpace = true) ?: return null
                        query.getOrPut(name) { ArrayList() } += value
                    }
                }
                return Target(segments.joinToString("/", prefix = "/"), segments, query)
            }

            /** Percent-decodes [text] once as UTF-8; null on a broken escape or malformed UTF-8. */
            fun decode(text: String, plusIsSpace: Boolean): String? {
                if ('%' !in text && !(plusIsSpace && '+' in text)) return text
                val bytes = ByteArrayOutputStream(text.length)
                var i = 0
                while (i < text.length) {
                    val c = text[i]
                    when {
                        c == '%' -> {
                            if (i + 2 > text.lastIndex) return null
                            val high = Character.digit(text[i + 1], HEX)
                            val low = Character.digit(text[i + 2], HEX)
                            if (high < 0 || low < 0) return null
                            bytes.write((high shl 4) or low)
                            i += 3
                            continue
                        }

                        c == '+' && plusIsSpace -> bytes.write(' '.code)

                        else -> bytes.write(c.code)
                    }
                    i++
                }
                return try {
                    Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes.toByteArray()))
                        .toString()
                } catch (_: CharacterCodingException) {
                    null
                }
            }
        }
    }

    internal companion object {
        private val EMPTY = ByteArray(0)
        private val NOSNIFF = "X-Content-Type-Options" to "nosniff"
        private val CHECK_NAME = Regex("""[a-z0-9_.-]{1,64}""")
        private val CHECK_TIMEOUT = 5.seconds
        private const val HEX = 16

        fun problem(status: Int, reason: String): WebResponse = WebResponse.text(reason, status).withHeader("Cache-Control", "no-store")

        /** Literal segments before parameters before a rest, segment by segment from the left. */
        fun compareShapes(a: List<Route.Segment>, b: List<Route.Segment>): Int {
            for (i in 0 until minOf(a.size, b.size)) {
                val byRank = a[i].rank.compareTo(b[i].rank)
                if (byRank != 0) return byRank
            }
            return a.size.compareTo(b.size)
        }

        /** The parsed parameters when [route]'s pattern fits [segments], else null. */
        fun match(route: Route, segments: List<String>): Map<PathParam<*>, Any>? {
            val pattern = route.segments
            val rest = pattern.lastOrNull() as? Route.Segment.Rest
            if (rest == null && segments.size != pattern.size) return null
            if (rest != null && segments.size < pattern.size) return null
            val values = HashMap<PathParam<*>, Any>()
            for ((index, segment) in pattern.withIndex()) {
                when (segment) {
                    is Route.Segment.Literal -> if (segments[index] != segment.text) return null

                    is Route.Segment.Param -> {
                        val raw = segments[index]
                        if (raw.isEmpty()) return null
                        values[segment.param] = segment.param.parse(raw) ?: return null
                    }

                    is Route.Segment.Rest -> values[segment.param] = SafePath.of(segments.subList(index, segments.size)) ?: return null
                }
            }
            return values
        }
    }
}
