package studio.sculk.resourcepack.ktor

import kotlinx.coroutines.future.future
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.resourcepack.HostedPack
import studio.sculk.resourcepack.PackHost
import studio.sculk.resourcepack.Sha1
import studio.sculk.web.ETag
import studio.sculk.web.HttpMethod
import studio.sculk.web.PathParam
import studio.sculk.web.RequestLimit
import studio.sculk.web.Routes
import studio.sculk.web.WebBody
import studio.sculk.web.WebEngine
import studio.sculk.web.WebLimits
import studio.sculk.web.WebResponse
import studio.sculk.web.WebServer
import studio.sculk.web.WebSettings
import studio.sculk.web.ktor.KtorWebEngine
import java.net.URI
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.minutes

/**
 * Where and how the embedded host listens.
 *
 * [web] is where it listens, as for any `sculk-web` server: its host defaults to the loopback
 * address, which only this machine reaches, so a client on another machine needs `0.0.0.0` or,
 * better, a reverse proxy in front. Its base path is the prefix requests arrive with; when a proxy
 * strips the prefix, leave it empty and keep it only in [publicUrl]. Forwarded headers count only
 * from its trusted proxies, so rate limits apply to the real client. The host takes no request
 * bodies and serves no health endpoint, whatever [web] says, and a [web] without a rate limit gets
 * [DEFAULT_REQUESTS] a minute per client address: a client that downloads its pack once per join
 * needs few.
 *
 * [publicUrl] is the address clients download from, such as `https://packs.example.com/mc`, and
 * defaults to the server's own `http` URL; set it whenever a proxy or another address sits in front.
 * At most [maxPacks] packs are published at once, holding at most [maxTotalBytes]
 * between them, since every pack is held in memory; a publish past either fails with
 * `SculkFailure.InvalidInput` and leaves what was published.
 *
 * At most [maxDownloads] pack downloads are in flight at once, and at most [maxDownloadsPerClient]
 * from one client address; a download over the first gets 503 and over the second 429, both with
 * `Retry-After`. `HEAD` requests and conditional requests the client's copy satisfies take no slot.
 */
@SculkExperimental
public class PackHostSettings(
    public val web: WebSettings,
    public val publicUrl: URI? = null,
    public val maxPacks: Int = DEFAULT_MAX_PACKS,
    public val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    public val maxDownloads: Int = DEFAULT_MAX_DOWNLOADS,
    public val maxDownloadsPerClient: Int = DEFAULT_MAX_DOWNLOADS_PER_CLIENT,
) {
    init {
        publicUrl?.let { url ->
            require((url.scheme == "http" || url.scheme == "https") && url.host != null && url.query == null && url.fragment == null) {
                "A public pack URL is http or https with a host and no query, not '$url'."
            }
        }
        require(maxPacks >= 1) { "maxPacks is at least 1, not $maxPacks." }
        require(maxTotalBytes >= 1) { "maxTotalBytes is at least 1, not $maxTotalBytes." }
        require(maxDownloads >= 1) { "maxDownloads is at least 1, not $maxDownloads." }
        require(maxDownloadsPerClient >= 1) { "maxDownloadsPerClient is at least 1, not $maxDownloadsPerClient." }
    }

    /** [web] as the host serves it: no request bodies, no health endpoint, and a rate limit. */
    internal fun served(): WebSettings = WebSettings(
        port = web.port,
        host = web.host,
        basePath = web.basePath,
        trustedProxies = web.trustedProxies,
        limits = WebLimits(
            maxBodyBytes = 0,
            requestTimeout = web.limits.requestTimeout,
            idleTimeout = web.limits.idleTimeout,
            maxTargetLength = web.limits.maxTargetLength,
            maxConcurrentRequests = web.limits.maxConcurrentRequests,
        ),
        rateLimit = web.rateLimit ?: RequestLimit(DEFAULT_REQUESTS, 1.minutes),
        health = null,
        clock = web.clock,
    )

    override fun toString(): String = "PackHostSettings($web, public ${publicUrl ?: "own URL"})"

    @SculkExperimental
    public companion object {
        /** Requests a minute per client address when [web] sets no rate limit. */
        public const val DEFAULT_REQUESTS: Int = 30
        public const val DEFAULT_MAX_PACKS: Int = 16

        /** 512 MiB: two full-size packs, or many ordinary ones. */
        public const val DEFAULT_MAX_TOTAL_BYTES: Long = 512L * 1024 * 1024
        public const val DEFAULT_MAX_DOWNLOADS: Int = 64
        public const val DEFAULT_MAX_DOWNLOADS_PER_CLIENT: Int = 4
    }
}

/**
 * A [PackHost] that serves packs itself over `sculk-web`. A pack is served at
 * `<publicUrl>/packs/<sha1>.zip`, so a new build gets a new URL and no cache can serve a stale pack.
 * Responses carry the SHA-1 as a strong `ETag`, and a matching `If-None-Match` gets 304 with no body.
 * Anything but a published pack's path, the health endpoint included, is 404.
 *
 * Thread-safe. It stops when the scope it started in closes, or at [close]; packs are held in memory.
 */
@SculkExperimental
public class EmbeddedPackHost private constructor(private val settings: PackHostSettings) :
    PackHost,
    SculkHandle {
    private val byName = ConcurrentHashMap<String, Served>()
    private val bySha1 = ConcurrentHashMap<String, Served>()

    @Volatile private var server: WebServer? = null

    private val slots = DownloadSlots(settings.maxDownloads, settings.maxDownloadsPerClient)

    // One copy per published build, shared by every response: a download never copies the pack.
    private class Served(val hosted: HostedPack, val body: WebBody.Bytes) {
        val etag: String = "\"${hosted.sha1.hex}\""
    }

    override val name: String get() = "Embedded"

    /** The URL packs are published under, without the trailing `/packs`. */
    public val publicUrl: URI
        get() = settings.publicUrl ?: URI.create(checkNotNull(server) { "The host has not started." }.url)

    /** The port bound, the chosen one when the settings asked for port 0. */
    public val port: Int get() = checkNotNull(server) { "The host has not started." }.port

    override suspend fun publish(packName: String, bytes: ByteArray): SculkResult<HostedPack> {
        HostedPack.requireName(packName)
        if (server?.isClosed != false) return SculkFailure.Closed("The embedded pack host")
        val sha1 = Sha1.of(bytes)
        val hosted = HostedPack(packName, URI.create("${publicUrl.toString().trimEnd('/')}/packs/$sha1.zip"), sha1, bytes.size.toLong())
        synchronized(this) {
            if (!byName.containsKey(packName) && byName.size >= settings.maxPacks) {
                return SculkFailure.InvalidInput(
                    "pack host",
                    "at most ${settings.maxPacks} packs",
                    "pack ${settings.maxPacks + 1}, '$packName'",
                )
            }
            // Distinct builds only: packs with the same SHA-1 share one stored copy.
            val kept = byName.filterKeys { it != packName }.values.associateBy { it.hosted.sha1.hex }
            val held = kept.values.sumOf { it.hosted.size } + if (sha1.hex in kept) 0 else hosted.size
            if (held > settings.maxTotalBytes) {
                return SculkFailure.InvalidInput(
                    "pack host",
                    "at most ${settings.maxTotalBytes} bytes of packs in memory",
                    "$held bytes with '$packName'",
                    "Unpublish packs no longer offered, or raise maxTotalBytes if the server has the memory.",
                )
            }
            val served = Served(hosted, bySha1[sha1.hex]?.body ?: WebBody.Bytes.of(bytes))
            byName.put(packName, served)?.let { old ->
                if (byName.values.none { it.hosted.sha1 == old.hosted.sha1 }) bySha1.remove(old.hosted.sha1.hex)
            }
            bySha1[sha1.hex] = served
        }
        return SculkResult.success(hosted)
    }

    /** Stops serving the pack named [packName]; false when none was published under it. */
    public fun unpublish(packName: String): Boolean = synchronized(this) {
        val old = byName.remove(packName) ?: return false
        if (byName.values.none { it.hosted.sha1 == old.hosted.sha1 }) bySha1.remove(old.hosted.sha1.hex)
        true
    }

    /** The packs published now. */
    public val published: List<HostedPack> get() = byName.values.map { it.hosted }

    override fun close() {
        server?.close()
    }

    private fun routes(): Routes {
        val file = PathParam.of("file", "<sha1>.zip") { segment ->
            segment.removeSuffix(".zip").takeIf {
                segment.endsWith(".zip") &&
                    SHA1.matches(it)
            }
        }
        return Routes.build {
            get("/packs/{file}", file) { request ->
                download(request.param(file), request.clientAddress, request.method == HttpMethod.HEAD, request.header("If-None-Match"))
            }
        }
    }

    /**
     * The response for the pack whose SHA-1 is [sha1Hex], sharing its stored body. A `GET` the
     * client's copy does not satisfy holds a download slot until the engine reports it sent.
     */
    internal fun download(sha1Hex: String, client: String, head: Boolean, ifNoneMatch: String?): WebResponse {
        val served = bySha1[sha1Hex] ?: return WebResponse.text("Not Found", NOT_FOUND)
        val response = WebResponse.bytes(served.body, ZIP, etag = served.etag)
            .withHeader("Cache-Control", "public, max-age=$CACHE_SECONDS")
        if (head || (ifNoneMatch != null && ETag.matches(ifNoneMatch, served.etag))) return response
        return when (slots.acquire(client)) {
            DownloadSlots.Refusal.NONE -> response.whenSent { slots.release(client) }
            DownloadSlots.Refusal.BUSY -> refused(SERVICE_UNAVAILABLE, "Service Unavailable")
            DownloadSlots.Refusal.CLIENT -> refused(TOO_MANY_REQUESTS, "Too Many Requests")
        }
    }

    private fun refused(status: Int, reason: String): WebResponse = WebResponse.text(reason, status)
        .withHeader("Retry-After", RETRY_SECONDS.toString())
        .withHeader("Cache-Control", "no-store")

    /** Downloads in flight, in total and per client address. */
    internal class DownloadSlots(private val max: Int, private val perClient: Int) {
        enum class Refusal { NONE, BUSY, CLIENT }

        private var total = 0
        private val byClient = HashMap<String, Int>()

        val inFlight: Int get() = synchronized(this) { total }

        fun acquire(client: String): Refusal = synchronized(this) {
            val held = byClient[client] ?: 0
            when {
                held >= perClient -> Refusal.CLIENT

                total >= max -> Refusal.BUSY

                else -> {
                    byClient[client] = held + 1
                    total++
                    Refusal.NONE
                }
            }
        }

        fun release(client: String): Unit = synchronized(this) {
            val held = byClient[client] ?: return
            if (held <= 1) byClient.remove(client) else byClient[client] = held - 1
            total--
        }
    }

    internal val downloadsInFlight: Int get() = slots.inFlight

    override fun toString(): String = "EmbeddedPackHost(${settings.publicUrl ?: server?.url}, ${byName.size} packs)"

    @SculkExperimental
    public companion object {
        private val SHA1 = Regex("[0-9a-f]{40}")
        private const val ZIP = "application/zip"
        private const val NOT_FOUND = 404
        private const val TOO_MANY_REQUESTS = 429
        private const val SERVICE_UNAVAILABLE = 503
        private const val RETRY_SECONDS = 5

        // A pack's URL names its hash, so a cached copy can never be stale.
        private const val CACHE_SECONDS = 86_400

        /**
         * Starts a host with [settings] on [engine], owned by [scope]: it stops when the scope closes at the latest,
         * or earlier with [close]. Fails with the engine's
         * `WebFailure.PortInUse` or `WebFailure.CannotBind`. Call it off every game thread.
         */
        public suspend fun open(
            scope: SculkScope,
            settings: PackHostSettings,
            engine: WebEngine = KtorWebEngine(),
        ): SculkResult<EmbeddedPackHost> {
            val host = EmbeddedPackHost(settings)
            return when (val started = WebServer.open(scope, settings.served(), host.routes(), engine)) {
                is SculkFailure -> started

                is SculkResult.Success -> {
                    host.server = started.value
                    SculkResult.success(host)
                }
            }
        }

        /** [open] for Java: runs in [scope] off every game thread and completes the future with the host or why it could not start. */
        @JvmStatic
        @JvmOverloads
        public fun openAsync(
            scope: SculkScope,
            settings: PackHostSettings,
            engine: WebEngine = KtorWebEngine(),
        ): CompletableFuture<SculkResult<EmbeddedPackHost>> =
            scope.future(scope.execution.dispatcher(ExecutionContext.Async)) { open(scope, settings, engine) }
    }
}
