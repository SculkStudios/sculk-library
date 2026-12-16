package studio.sculk.discord

import kotlinx.coroutines.future.await
import studio.sculk.annotation.SculkExperimental
import studio.sculk.http.BoundedBody
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.time.Duration

/**
 * How Sculk talks HTTP to Discord: one request, one response, no retries (the caller owns those).
 * [jdk] is the real one; a test may answer from memory. A transport failure throws [IOException].
 */
@SculkExperimental
public fun interface DiscordHttp {
    /** Sends [request] once and returns Discord's response, whatever its status; throws [java.io.IOException] when none arrived. */
    public suspend fun send(request: DiscordHttpRequest): DiscordHttpResponse

    @SculkExperimental
    public companion object {
        private val shared: HttpClient by lazy { client() }

        /** Discord answers with a message or an error, a few kilobytes; a larger answer fails as an [IOException]. */
        public const val MAX_RESPONSE_BYTES: Long = 1024L * 1024

        /**
         * The JDK's HTTP client, shared by every webhook unless [client] is given. It follows no
         * redirects: Discord's API never redirects, and following one would send the token elsewhere.
         */
        public fun jdk(client: HttpClient? = null): DiscordHttp {
            val http = client ?: shared
            return DiscordHttp { request ->
                val builder = HttpRequest.newBuilder(
                    request.uri,
                ).method(request.method, HttpRequest.BodyPublishers.ofByteArray(request.body()))
                request.headers.forEach { (name, value) -> builder.header(name, value) }
                val response = http.sendAsync(builder.build(), BoundedBody.bytes(MAX_RESPONSE_BYTES)).await()
                val headers = response.headers().map().mapNotNull { (name, values) -> values.firstOrNull()?.let { name to it } }
                DiscordHttpResponse(response.statusCode(), headers, response.body())
            }
        }

        private fun client(): HttpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()
    }
}

/** A request to Discord. Its [uri] may hold a webhook token, so [toString] shows nothing of the path after the webhook's id. */
@SculkExperimental
public class DiscordHttpRequest(
    public val method: String,
    public val uri: URI,
    headers: List<Pair<String, String>>,
    body: ByteArray = ByteArray(0),
) {
    public val headers: List<Pair<String, String>> = headers.toList()
    private val content = body.copyOf()

    /** A copy of the body. */
    public fun body(): ByteArray = content.copyOf()

    /** The body as UTF-8, for a test reading JSON. */
    public fun text(): String = String(content, Charsets.UTF_8)

    /** The first value of header [name], compared without case, or null. */
    public fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

    override fun toString(): String = "DiscordHttpRequest($method ${uri.host}${shownPath()})"

    // The token follows the id in every webhook call, whatever comes after it; any other path may hold one at its end.
    private fun shownPath(): String {
        val path = uri.path.orEmpty()
        val webhook = path.indexOf(WEBHOOKS)
        if (webhook < 0) return "${path.substringBeforeLast('/')}/…"
        return "${path.take(webhook)}$WEBHOOKS${path.substring(webhook + WEBHOOKS.length).substringBefore('/')}/…"
    }

    private companion object {
        const val WEBHOOKS = "/webhooks/"
    }
}

/** Discord's answer. Header names are compared without case. */
@SculkExperimental
public class DiscordHttpResponse(public val status: Int, headers: List<Pair<String, String>>, body: ByteArray) {
    public val headers: List<Pair<String, String>> = headers.toList()
    private val content = body.copyOf()

    /** A copy of the body. */
    public fun body(): ByteArray = content.copyOf()

    /** The body as UTF-8. */
    public fun text(): String = String(content, Charsets.UTF_8)

    /** The first value of header [name], matched without case, or null when the response has none. */
    public fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

    override fun toString(): String = "DiscordHttpResponse($status, ${content.size} bytes)"
}
