package studio.sculk.licensing

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.http.BodyTooLargeException
import studio.sculk.http.BoundedBody
import studio.sculk.runtime.PlatformInfo
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.SecureRandom
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

internal val requestLimit = 15.seconds
internal const val BODY_LIMIT = 16384L

/**
 * Per-release settings. Root values are unpadded base64url Ed25519 public keys.
 * [helpUrl] optionally points to an HTTPS page with a section per code, such as #lk-20. The client never fetches it.
 */
@SculkExperimental
public class LicenseProduct(
    public val id: String,
    public val displayName: String,
    roots: Map<String, String>,
    revokedKids: Set<String>,
    endpoints: List<String>,
    public val checksEnd: Instant,
    internal val releaseEnv: String = "prod",
    internal val helpUrl: String? = null,
) {
    internal val endpoints = endpoints.map { https(URI.create(it.trimEnd('/'))) }
    internal val revokedKids: Set<String> = java.util.Set.copyOf(revokedKids)
    private val pinned = roots.mapValues { (name, text) ->
        require(name.startsWith("$releaseEnv-"))
        val raw = requireNotNull(Envelope.decode(text)) { "Invalid root encoding." }
        require(Ed25519.validPoint(raw)) { "Invalid Ed25519 root." }
        raw
    }

    init {
        require(validProduct(id)) { "A product needs its own lower-case slug." }
        require(displayName.isNotBlank() && displayName.none(Char::isISOControl))
        helpUrl?.let {
            require(it.all { char -> char in '!'..'~' })
            https(URI.create(it))
        }
        require(releaseEnv == "prod" || releaseEnv == "test")
        require(pinned.isNotEmpty() && this.endpoints.isNotEmpty())
        require(this.revokedKids.all { Regex("(test|prod)-[a-z0-9-]{1,48}").matches(it) })
    }

    internal fun help(lk: String): String = helpUrl?.let { " Help: $it#${lk.lowercase()}" }.orEmpty()

    internal fun context(revoked: Set<String>, now: Long): VerificationContext =
        VerificationContext(pinned, java.util.Set.copyOf(revokedKids + revoked), releaseEnv, now)
}

private fun https(uri: URI): URI {
    require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrEmpty()) { "A licence endpoint requires HTTPS." }
    require(uri.userInfo == null && uri.rawQuery == null && uri.rawFragment == null)
    return uri
}

private val random = SecureRandom()

internal fun validProduct(id: String): Boolean = Regex("[a-z0-9][a-z0-9-]{1,31}").matches(id) && id != "sculk"

internal fun newId(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16).also(random::nextBytes))

internal fun majorOf(version: String): Int = requireNotNull(Regex("""^([0-9]{1,9})(?:$|[.\-+])""").find(version)) {
    "A plugin version must begin with its major version."
}.groupValues[1].toInt()

private fun String.field(limit: Int): String = filterNot(Char::isISOControl).take(limit).dropLastWhile(Char::isHighSurrogate)

/** One attempt. A retry receives its own nonce. The encoded body contains the key and must be sent only to [endpoint]. */
@SculkExperimental
public class LicenseRequest internal constructor(
    public val endpoint: URI,
    public val key: Secret,
    public val product: String,
    public val productVersion: String,
    public val installId: String,
    public val nonce: String,
    public val deactivation: Boolean,
    private val now: Long,
    private val platform: PlatformInfo?,
    private val build: BuildMarkers?,
) {
    /** The UTF-8 JSON body for this attempt. Do not log it. */
    public fun body(): ByteArray = buildJsonObject {
        put("v", 1)
        put("key", key.reveal())
        put("product", product)
        put("install_id", installId)
        put("nonce", nonce)
        if (!deactivation) {
            put("version", productVersion.field(32))
            put("ts", now.coerceAtLeast(0))
            putJsonObject("client") {
                put("lib", "sculk-licensing/$LICENSE_VERSION".field(40))
                val kind = when (platform?.kind) {
                    null -> "other"
                    PlatformInfo.Kind.VELOCITY -> "velocity"
                    else -> "paper"
                }
                put("platform", kind)
                put("mc", platform?.minecraft?.toString().orEmpty().field(16))
                put("java", Runtime.version().toString().field(16))
                val os = System.getProperty("os.name", "").lowercase()
                val family = when {
                    os.startsWith("linux") -> "linux"
                    os.startsWith("windows") -> "windows"
                    os.startsWith("mac") || os.startsWith("darwin") -> "macos"
                    else -> "other"
                }
                put("os", family)
            }
            if (build != null) {
                putJsonObject("build") {
                    put("user", build.user?.let { JsonPrimitive(it.field(32)) } ?: JsonNull)
                    putJsonArray("n") {
                        build.nonces.forEach { add(it?.let { value -> JsonPrimitive(value.field(64)) } ?: JsonNull) }
                    }
                }
            }
        }
    }.toString().encodeToByteArray()
}

/**
 * An unverified reply. A null status represents no connection. The caller owns its copy of the bytes.
 * Supply the service's X-Request-Id UUID as [requestId] for support. It has no effect on verification.
 */
@SculkExperimental
public class LicenseResponse(
    public val status: Int?,
    body: ByteArray? = null,
    public val retryAfter: Duration? = null,
    internal val requestId: String? = null,
) {
    internal var issue: ConnectionIssue? = null
        private set

    internal constructor(issue: ConnectionIssue) : this(status = null) {
        this.issue = issue
    }

    internal val bytes = body?.copyOf(minOf(body.size, BODY_LIMIT.toInt() + 1))
}

/** Supplies a raw reply for one request. Implementations must suspend cooperatively and respect cancellation. */
@SculkExperimental
public fun interface LicenseProvider {
    public suspend fun validate(request: LicenseRequest): LicenseResponse
}

/** Sends each request through the chosen transport. Verification remains with the client. */
@SculkExperimental
public class SculkLicensingProvider(private val transport: LicenseTransport = LicenseTransport.jdk()) : LicenseProvider {
    override suspend fun validate(request: LicenseRequest): LicenseResponse = transport.post(request.endpoint, request.body())
}

/** One HTTPS exchange. The body contains private data and must never be logged or redirected. */
@SculkExperimental
public fun interface LicenseTransport {
    public suspend fun post(endpoint: URI, body: ByteArray): LicenseResponse

    @SculkExperimental
    public companion object {
        /** Uses the JVM's TLS settings, no redirects, a 16 KiB streaming cap and a deadline including the body. */
        public fun jdk(): LicenseTransport = JdkTransport
    }
}

internal object JdkTransport : LicenseTransport {
    fun client(): HttpClient = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(requestLimit.toJavaDuration())
        .build()

    fun handler(status: AtomicReference<Int?>, id: AtomicReference<String?> = AtomicReference()): HttpResponse.BodyHandler<ByteArray> =
        HttpResponse.BodyHandler { info ->
            id.set(info.headers().firstValue("x-request-id").orElse(null))
            status.set(info.statusCode())
            BoundedBody.bytes(BODY_LIMIT).apply(info)
        }

    override suspend fun post(endpoint: URI, body: ByteArray): LicenseResponse = post(https(endpoint), body, client())

    internal suspend fun post(endpoint: URI, body: ByteArray, client: HttpClient): LicenseResponse {
        val request = HttpRequest.newBuilder(endpoint)
            .header("Content-Type", "application/json; charset=utf-8")
            .timeout(requestLimit.toJavaDuration())
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build()
        val status = AtomicReference<Int?>()
        val id = AtomicReference<String?>()
        try {
            val reply = withTimeoutOrNull(requestLimit) { client.sendAsync(request, handler(status, id)).await() }
                ?: return LicenseResponse(ConnectionIssue.TIMEOUT)
            val retry = reply.headers().firstValue("Retry-After").orElse(null)
            return LicenseResponse(reply.statusCode(), reply.body(), retry?.let { retryAfter(it, Instant.now()) }, id.get())
        } catch (_: BodyTooLargeException) {
            // Preserve the over-limit classification without retaining any body bytes from the connection.
            return LicenseResponse(status.get(), ByteArray(BODY_LIMIT.toInt() + 1), requestId = id.get())
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            return ConnectionIssue.of(failure)?.let { LicenseResponse(it) } ?: LicenseResponse(null)
        } finally {
            client.shutdownNow()
        }
    }

    internal fun retryAfter(header: String, now: Instant): Duration? {
        val delta = header.trim().toLongOrNull() ?: try {
            ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() - now.epochSecond
        } catch (_: java.time.DateTimeException) {
            return null
        }
        return delta.coerceIn(0, 3600).seconds
    }
}
