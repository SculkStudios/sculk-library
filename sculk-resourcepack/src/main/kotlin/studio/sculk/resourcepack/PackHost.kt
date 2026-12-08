package studio.sculk.resourcepack

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.future.await
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import java.util.concurrent.CompletableFuture
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/**
 * Where clients download packs from. [publish] makes bytes available and answers with the URL and
 * the SHA-1 an offer needs; the embedded host in `sculk-resourcepack-ktor` serves them itself, and
 * [ExternalPackHost] points at a server someone else runs.
 *
 * Implementations are thread-safe, and [publish] may do I/O: call it from a coroutine off every game
 * thread, as `withAsync { host.publish(...) }`.
 */
@SculkExperimental
public interface PackHost {
    /** For messages, such as "Embedded" or "External". */
    public val name: String

    /**
     * Publishes [bytes] as the pack named [packName] (1 to 64 of `a-z`, `0-9`, `_`, `-`, `.`), replacing
     * an earlier pack of that name, and returns where clients download it.
     */
    public suspend fun publish(packName: String, bytes: ByteArray): SculkResult<HostedPack>
}

/** A pack a [PackHost] serves: its [url], [sha1] and [size] in bytes. */
@SculkExperimental
public class HostedPack(public val name: String, public val url: URI, public val sha1: Sha1, public val size: Long) {
    /** An offer of this pack, by default with the stable id [PackIds.server] gives [owner] and [name]. */
    public fun descriptor(
        owner: String,
        prompt: String? = null,
        required: Boolean = false,
        id: UUID = PackIds.server(owner, name),
    ): PackDescriptor = PackDescriptor(id, url, sha1, prompt, required)

    override fun toString(): String = "HostedPack($name, $url, $sha1, $size bytes)"

    @SculkExperimental
    public companion object {
        private val NAME = Regex("[a-z0-9_.-]{1,64}")

        /** Throws [IllegalArgumentException] unless [packName] is a valid pack name. */
        public fun requireName(packName: String) {
            require(NAME.matches(packName) && packName != "." && packName != "..") {
                "A pack name is 1 to 64 of a-z, 0-9, '_', '-', '.', not '$packName'."
            }
        }
    }
}

/** Why a pack could not be published or checked. */
@SculkExperimental
public sealed class PackFailure : SculkFailure() {
    /** The host serves something other than the pack: the operator uploaded a different build. */
    @SculkExperimental
    public class HashMismatch(public val url: URI, public val expected: Sha1, public val served: Sha1) : PackFailure() {
        override val message: String get() = "$url serves a pack with SHA-1 $served, not $expected."
        override val hint: String get() = "Upload the pack this server built, or let it publish through the embedded host."
    }

    /** The host answered with an HTTP error, or more bytes than the limit. */
    @SculkExperimental
    public class Unreachable(public val url: URI, public val reason: String, override val cause: Throwable? = null) : PackFailure() {
        override val message: String get() = "Could not download $url: $reason."
        override val hint: String get() = "Check the URL from this machine; clients must reach it too."
    }

    /** The URL is plain http, or names a loopback, private or link-local address, and the caller did not allow it. */
    @SculkExperimental
    public class Refused(public val url: URI, public val reason: String) : PackFailure() {
        override val message: String get() = "Refused to download $url: $reason."
        override val hint: String get() = "Use an https URL on a public host, or pass allowPrivateNetwork = true for a host you run."
    }
}

/**
 * Packs uploaded somewhere else, such as a CDN, under [baseUrl]: the pack named `name` downloads from
 * `baseUrl/name.zip`. [publish] computes the SHA-1 of the bytes it is given; the operator uploads the
 * same bytes. With [verify], [publish] downloads the URL (at most [maxBytes], within [operationTimeout]) and
 * fails with [PackFailure.HashMismatch] when it serves anything else, so a stale upload never reaches a
 * client as a failed download. Verifying follows [fetch]'s rules, [allowPrivateNetwork] included.
 */
@SculkExperimental
public class ExternalPackHost(
    public val baseUrl: URI,
    public val verify: Boolean = false,
    public val maxBytes: Long = DEFAULT_MAX_BYTES,
    public val operationTimeout: Duration = 30.seconds,
    public val allowPrivateNetwork: Boolean = false,
) : PackHost {
    init {
        require(baseUrl.scheme == "http" || baseUrl.scheme == "https") { "A pack base URL is http or https, not '$baseUrl'." }
        require(baseUrl.host != null && baseUrl.query == null && baseUrl.fragment == null) {
            "A pack base URL has a host and no query, not '$baseUrl'."
        }
        require(maxBytes > 0) { "maxBytes is positive, not $maxBytes." }
        require(operationTimeout.isPositive() && operationTimeout.isFinite()) {
            "operationTimeout is positive and finite, not $operationTimeout."
        }
    }

    override val name: String get() = "External"

    override suspend fun publish(packName: String, bytes: ByteArray): SculkResult<HostedPack> {
        HostedPack.requireName(packName)
        val url = URI.create("${baseUrl.toString().trimEnd('/')}/$packName.zip")
        val sha1 = Sha1.of(bytes)
        if (verify) {
            when (val served = fetch(url, maxBytes, operationTimeout, allowPrivateNetwork)) {
                is SculkFailure -> return served
                is SculkResult.Success -> if (served.value.sha1 != sha1) return PackFailure.HashMismatch(url, sha1, served.value.sha1)
            }
        }
        return SculkResult.success(HostedPack(packName, url, sha1, bytes.size.toLong()))
    }

    override fun toString(): String = "ExternalPackHost($baseUrl)"

    @SculkExperimental
    public companion object {
        /** The largest pack a vanilla client accepts, 250 MiB. */
        public const val DEFAULT_MAX_BYTES: Long = 250L * 1024 * 1024

        /**
         * Downloads the pack at [url], at most [maxBytes] within [operationTimeout], and describes it with the
         * SHA-1 of what was served: for a pack someone else built and hosts. Does network I/O.
         *
         * Only `https` to public addresses unless [allowPrivateNetwork]: plain `http`, and a host that
         * resolves to a loopback, private, carrier-grade NAT, link-local or wildcard address, fail
         * with [PackFailure.Refused], each redirect (at most three) checked again, so a configured
         * URL cannot reach into the server's own network. [operationTimeout] bounds the whole fetch, redirects
         * and body included; a malformed redirect fails with [PackFailure.Unreachable].
         */
        public suspend fun fetch(
            url: URI,
            maxBytes: Long = DEFAULT_MAX_BYTES,
            operationTimeout: Duration = 30.seconds,
            allowPrivateNetwork: Boolean = false,
        ): SculkResult<HostedPack> {
            val client = HttpClient.newBuilder().followRedirects(
                HttpClient.Redirect.NEVER,
            ).connectTimeout(operationTimeout.toJavaDuration()).build()
            return try {
                // One deadline for every redirect and the whole body, so a server that trickles bytes cannot hold the
                // fetch open; timed on the I/O dispatcher, so it is wall time even under a test's virtual time.
                withContext(Dispatchers.IO) {
                    withTimeoutOrNull(operationTimeout) { download(client, url, maxBytes, operationTimeout, allowPrivateNetwork) }
                }
                    ?: PackFailure.Unreachable(url, "no complete response within $operationTimeout")
            } catch (failure: IOException) {
                PackFailure.Unreachable(url, failure.message ?: failure::class.simpleName.orEmpty(), failure)
            } catch (malformed: IllegalArgumentException) {
                PackFailure.Unreachable(url, "a malformed URL or redirect", malformed)
            } finally {
                client.close()
            }
        }

        private suspend fun download(
            client: HttpClient,
            url: URI,
            maxBytes: Long,
            operationTimeout: Duration,
            allowPrivateNetwork: Boolean,
        ): SculkResult<HostedPack> {
            var target = url
            var response: HttpResponse<InputStream>
            var redirects = 0
            while (true) {
                refusal(target, allowPrivateNetwork)?.let { return it }
                val request = HttpRequest.newBuilder(target).timeout(operationTimeout.toJavaDuration()).GET().build()
                response = client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream()).await()
                val location = response.headers().firstValue("Location").orElse(null)
                if (response.statusCode() !in REDIRECTS || location == null) break
                response.body().close()
                if (++redirects > MAX_REDIRECTS) return PackFailure.Unreachable(url, "more than $MAX_REDIRECTS redirects")
                target = target.resolve(location)
            }
            if (response.statusCode() != HTTP_OK) {
                response.body().close()
                return PackFailure.Unreachable(url, "HTTP ${response.statusCode()}")
            }
            // Interruptible, so the deadline's cancellation stops a blocked read; the stream closes either way.
            val bytes = runInterruptible(Dispatchers.IO) { response.body().use { readAtMost(it, maxBytes) } }
                ?: return PackFailure.Unreachable(url, "more than $maxBytes bytes")
            val name = url.path.substringAfterLast('/').substringBeforeLast('.').ifEmpty { "pack" }
            return SculkResult.success(HostedPack(name, url, Sha1.of(bytes), bytes.size.toLong()))
        }

        /** All of [input], or null as soon as it exceeds [maxBytes]. */
        private fun readAtMost(input: InputStream, maxBytes: Long): ByteArray? {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(BUFFER)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) return out.toByteArray()
                total += read
                if (total > maxBytes) return null
                out.write(buffer, 0, read)
            }
        }

        // Resolves the host; the connection resolves it again, so this bounds mistakes in
        // configuration rather than an attacker who controls DNS.
        private suspend fun refusal(url: URI, allowPrivateNetwork: Boolean): PackFailure.Refused? {
            if (allowPrivateNetwork) return null
            if (url.scheme != "https") return PackFailure.Refused(url, "not https")
            val host = url.host ?: return PackFailure.Refused(url, "no host")
            val addresses = try {
                // A lookup ignores interrupts; awaiting it rather than running it lets the fetch's deadline give up on a hung resolver.
                CompletableFuture.supplyAsync({ InetAddress.getAllByName(host).toList() }, Dispatchers.IO.asExecutor()).await()
            } catch (unknown: UnknownHostException) {
                return PackFailure.Refused(url, "the host does not resolve")
            }
            val private = addresses.firstOrNull {
                it.isLoopbackAddress || it.isSiteLocalAddress || it.isLinkLocalAddress || it.isAnyLocalAddress ||
                    // IPv6 unique local addresses, fc00::/7, which isSiteLocalAddress does not cover.
                    (it is Inet6Address && (it.address[0].toInt() and UNIQUE_LOCAL_MASK) == UNIQUE_LOCAL_PREFIX) ||
                    // Carrier-grade NAT, 100.64.0.0/10: shared address space inside a provider's or cloud's network.
                    (it is Inet4Address && it.address[0].toInt() == CGNAT_FIRST && (it.address[1].toInt() and CGNAT_MASK) == CGNAT_SECOND)
            }
            return private?.let { PackFailure.Refused(url, "${it.hostAddress} is not a public address") }
        }

        private const val HTTP_OK = 200
        private const val BUFFER = 64 * 1024
        private const val MAX_REDIRECTS = 3
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
        private const val UNIQUE_LOCAL_MASK = 0xFE
        private const val UNIQUE_LOCAL_PREFIX = 0xFC
        private const val CGNAT_FIRST = 100
        private const val CGNAT_SECOND = 64
        private const val CGNAT_MASK = 0xC0
    }
}
