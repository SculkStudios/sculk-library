package studio.sculk.discord

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.ceil
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** How a [DiscordWebhook] behaves. */
@SculkExperimental
public class WebhookSettings(
    /**
     * Whether the webhook was created by this bot's application. Only such a webhook may send
     * interactive buttons and selects; any webhook may send layout, text, media and link buttons.
     */
    public val applicationOwned: Boolean = false,
    /**
     * Retries after a 429, or after a 5xx to an edit or a delete, before giving up. A 5xx to a send is
     * never retried: Discord may have stored the message before failing, and a retry would post it
     * twice. Retries after a 5xx back off exponentially from one second with random jitter.
     */
    public val maxRetries: Int = 3,
    /** The longest rate-limit wait accepted; a longer one fails with [DiscordFailure.RateLimited] at once. */
    public val maxRetryWait: Duration = 30.seconds,
    /** The limit on one HTTP exchange. */
    public val requestTimeout: Duration = 15.seconds,
    /** Discord's API root. Only a test or a trusted proxy changes it; the token is sent there. */
    public val apiBase: URI = URI.create("https://discord.com/api/v10"),
    /** Sends that may wait behind the one in flight; past it, [overflow] decides. */
    public val maxQueued: Int = 50,
    /** What happens to a send when [maxQueued] sends already wait. */
    public val overflow: WebhookOverflow = WebhookOverflow.REJECT_NEWEST,
) {
    init {
        require(maxRetries >= 0) { "maxRetries must not be negative." }
        require(maxQueued >= 0) { "maxQueued must not be negative." }
        require(maxRetryWait >= Duration.ZERO && requestTimeout > Duration.ZERO) { "Waits and timeouts must be positive." }
    }
}

/** What a [DiscordWebhook] does with a send when its queue is full; either way the loser gets [DiscordFailure.Busy]. */
@SculkExperimental
public enum class WebhookOverflow {
    /** The new send is refused, and the queued ones keep their places. */
    REJECT_NEWEST,

    /** The longest-waiting send is dropped to make room, for feeds where only the latest state matters. */
    DROP_OLDEST,
}

/**
 * Per-message overrides for a webhook send. A blank [username] or [avatarUrl], as an empty config value
 * gives, is no override: the webhook's own name or avatar is shown.
 */
@SculkExperimental
public class WebhookOptions(
    username: String? = null,
    avatarUrl: String? = null,
    /** Sends into this thread of the webhook's channel, unarchiving it. */
    public val threadId: Snowflake? = null,
    /** In a forum or media channel, creates a thread with this name for the message. */
    public val threadName: String? = null,
) {
    /** Shown instead of the webhook's name, 1 to 80 characters; null when none was given or it was blank. */
    public val username: String? = username?.takeUnless { it.isBlank() }

    /** Shown instead of the webhook's avatar; null when none was given or it was blank. */
    public val avatarUrl: String? = avatarUrl?.takeUnless { it.isBlank() }
}

/** A message Discord stored. */
@SculkExperimental
public class SentMessage(public val id: Snowflake, public val channelId: Snowflake) {
    override fun toString(): String = "SentMessage($id in $channelId)"
}

/**
 * A Discord webhook over plain HTTP, with no bot and no gateway. Every send validates the message
 * first, waits for Discord to store it (`wait=true`, so a rejected message is a failure, never a
 * silent loss), adds `with_components=true` whenever the message has components, and honours rate
 * limits: it sleeps out an exhausted bucket before sending and retries a 429 after `retry_after`.
 * Sends through one webhook are serialised, so messages arrive in call order. While Discord is slow
 * or rate limiting, at most [WebhookSettings.maxQueued] sends wait their turn; the rest fail with
 * [DiscordFailure.Busy] as [WebhookSettings.overflow] decides, so a flood never piles up in memory.
 *
 * The token never leaves this object except to [WebhookSettings.apiBase]: [toString], failures
 * and logs show the id only.
 *
 * Threading: suspends off any game thread; call it from a coroutine on any context.
 */
@SculkExperimental
public class DiscordWebhook private constructor(
    public val id: Snowflake,
    private val token: Secret,
    private val settings: WebhookSettings,
    private val http: DiscordHttp,
) {
    private val gate = Any()
    private val waiting = ArrayDeque<CompletableDeferred<Boolean>>()
    private var holder: CompletableDeferred<Boolean>? = null

    // Set and read only by the send whose turn it is: until when Discord answers 429, and whether that is for the whole bot.
    private var blocked: Blocked? = null

    private class Blocked(val until: TimeSource.Monotonic.ValueTimeMark, val global: Boolean)

    /** Sends [message]. Fails with [DiscordFailure.Invalid] before any request when Discord would reject it. */
    public suspend fun send(message: DiscordMessage, options: WebhookOptions = WebhookOptions()): SculkResult<SentMessage> {
        val problems = buildList {
            (message.validate() as? DiscordFailure.Invalid)?.let { addAll(it.problems) }
            options.username?.let { addAll(MessageValidator.webhookUsername(it)) }
            if (options.threadId != null && options.threadName != null) add("a send names both an existing thread and a new one")
            if (!settings.applicationOwned && MessageValidator.hasInteractive(message)) {
                add("interactive buttons and selects need a webhook owned by the bot's application; use link buttons")
            }
        }
        if (problems.isNotEmpty()) return DiscordFailure.Invalid("webhook message", problems)
        val extra = buildMap {
            options.username?.let { put("username", it) }
            options.avatarUrl?.let { put("avatar_url", it) }
            options.threadName?.let { put("thread_name", it) }
        }
        val query = buildList {
            add("wait" to "true")
            options.threadId?.let { add("thread_id" to it.toString()) }
            if (hasComponents(message)) add("with_components" to "true")
        }
        return exchange("POST", "", query, message, extra).let(::sent)
    }

    /** Replaces message [messageId], which this webhook sent, with [message]. */
    public suspend fun edit(messageId: Snowflake, message: DiscordMessage, threadId: Snowflake? = null): SculkResult<SentMessage> {
        (message.validate() as? DiscordFailure.Invalid)?.let { return DiscordFailure.Invalid("webhook message", it.problems) }
        val query = buildList {
            threadId?.let { add("thread_id" to it.toString()) }
            if (hasComponents(message)) add("with_components" to "true")
        }
        return exchange("PATCH", "/messages/$messageId", query, message, emptyMap()).let(::sent)
    }

    /** Deletes message [messageId], which this webhook sent. */
    public suspend fun delete(messageId: Snowflake, threadId: Snowflake? = null): SculkResult<Unit> {
        val query = threadId?.let { listOf("thread_id" to it.toString()) } ?: emptyList()
        return when (val result = exchange("DELETE", "/messages/$messageId", query, null, emptyMap())) {
            is SculkFailure -> result
            is SculkResult.Success -> SculkResult.ok()
        }
    }

    override fun toString(): String = "DiscordWebhook($id)"

    private fun hasComponents(message: DiscordMessage): Boolean = when (message) {
        is ComponentsMessage -> true
        is ClassicMessage -> message.rows.isNotEmpty()
    }

    private fun sent(result: SculkResult<DiscordHttpResponse>): SculkResult<SentMessage> {
        val response = when (result) {
            is SculkFailure -> return result
            is SculkResult.Success -> result.value
        }
        val json = parse(response.text()) as? JsonObject
        val id = (json?.get("id") as? JsonPrimitive)?.content?.let(Snowflake::parseOrNull)
        val channel = (json?.get("channel_id") as? JsonPrimitive)?.content?.let(Snowflake::parseOrNull)
        if (id == null || channel == null) return DiscordFailure.Unreachable("Discord's answer did not describe the message")
        return SculkResult.success(SentMessage(id, channel))
    }

    private suspend fun exchange(
        method: String,
        suffix: String,
        query: List<Pair<String, String>>,
        message: DiscordMessage?,
        extra: Map<String, String>,
    ): SculkResult<DiscordHttpResponse> {
        val request = request(method, suffix, query, message, extra)
        val turn = CompletableDeferred<Boolean>()
        synchronized(gate) {
            when {
                holder == null -> {
                    holder = turn
                    turn.complete(true)
                }

                waiting.size < settings.maxQueued -> waiting.addLast(turn)

                settings.overflow == WebhookOverflow.DROP_OLDEST && waiting.isNotEmpty() -> {
                    waiting.removeFirst().complete(false)
                    waiting.addLast(turn)
                }

                else -> return DiscordFailure.Busy(waiting.size)
            }
        }
        val granted = try {
            turn.await()
        } catch (cancelled: CancellationException) {
            // A turn granted as the caller was cancelled must pass on, or every later send waits forever.
            synchronized(gate) { if (!waiting.remove(turn) && holder === turn) release() }
            throw cancelled
        }
        if (!granted) return DiscordFailure.Busy(settings.maxQueued)
        return try {
            attempts(request)
        } finally {
            release()
        }
    }

    private fun release() {
        synchronized(gate) {
            val next = waiting.removeFirstOrNull()
            holder = next
            next?.complete(true)
        }
    }

    private suspend fun attempts(request: DiscordHttpRequest): SculkResult<DiscordHttpResponse> {
        var attempt = 0
        while (true) {
            blocked?.let { block ->
                val wait = -block.until.elapsedNow()
                if (wait > settings.maxRetryWait) return DiscordFailure.RateLimited(wait, block.global)
                if (wait.isPositive()) delay(wait)
            }
            val response = try {
                withTimeoutOrNull(settings.requestTimeout) { http.send(request) }
                    ?: return DiscordFailure.Unreachable("no answer within ${settings.requestTimeout}")
            } catch (error: IOException) {
                return DiscordFailure.Unreachable(redact(error.message ?: error::class.simpleName.orEmpty()))
            }
            remember(response)
            when {
                response.status in 200..299 -> return SculkResult.success(response)

                response.status == 429 -> {
                    val body = parse(response.text()) as? JsonObject
                    val global = (body?.get("global") as? JsonPrimitive)?.booleanOrNull == true ||
                        response.header("X-RateLimit-Global") != null
                    val wait = retryAfter(response, body)
                    // Kept for the sends after this one too, also when this one gives up or its caller leaves.
                    block(wait, global)
                    if (attempt >= settings.maxRetries || wait > settings.maxRetryWait) return DiscordFailure.RateLimited(wait, global)
                    attempt++
                }

                response.status >= 500 -> {
                    if (request.method == "POST") {
                        return DiscordFailure.Unreachable(
                            "Discord answered ${response.status}; the message may have been posted, so the send was not retried",
                        )
                    }
                    if (attempt >= settings.maxRetries) return DiscordFailure.Unreachable("Discord answered ${response.status}")
                    delay(backoff(attempt))
                    attempt++
                }

                else -> return rejected(response)
            }
        }
    }

    // Jittered, so servers that saw the same outage do not retry in step.
    private fun backoff(attempt: Int): Duration = RETRY_BASE * (1 shl attempt) * Random.nextDouble(JITTER_FLOOR, 1.0)

    /** Sleeps out a bucket Discord reports as empty, before the next request rather than after a 429. */
    private fun remember(response: DiscordHttpResponse) {
        val remaining = response.header("X-RateLimit-Remaining")?.toIntOrNull()
        val resetAfter = response.header("X-RateLimit-Reset-After")?.toDoubleOrNull()
        if (remaining == 0 && resetAfter != null && resetAfter > 0) {
            block(secondsOf(resetAfter), global = false)
        }
    }

    private fun block(wait: Duration, global: Boolean) {
        val until = TimeSource.Monotonic.markNow() + wait
        if (blocked?.let { it.until >= until } != true) blocked = Blocked(until, global)
    }

    private fun retryAfter(response: DiscordHttpResponse, body: JsonObject?): Duration {
        val fromBody = (body?.get("retry_after") as? JsonPrimitive)?.doubleOrNull
        val fromHeader = response.header("Retry-After")?.toDoubleOrNull()
        return secondsOf(fromBody ?: fromHeader ?: 1.0)
    }

    private fun rejected(response: DiscordHttpResponse): SculkFailure {
        val body = parse(response.text()) as? JsonObject
        val code = (body?.get("code") as? JsonPrimitive)?.intOrNull
        if (response.status == 404 && (code == null || code == UNKNOWN_WEBHOOK)) return DiscordFailure.WebhookGone()
        val text = (body?.get("message") as? JsonPrimitive)?.content ?: "no detail"
        val details = body?.get("errors")?.let { errors -> buildList { collectErrors(errors, "", this) } }.orEmpty()
        val shown = if (details.isEmpty()) text else "$text (${details.take(MAX_ERRORS_SHOWN).joinToString("; ")})"
        return DiscordFailure.Rejected(response.status, code, redact(shown))
    }

    private fun collectErrors(element: JsonElement, path: String, into: MutableList<String>) {
        if (element !is JsonObject) return
        (element["_errors"] as? JsonArray)?.forEach { error ->
            val message = ((error as? JsonObject)?.get("message") as? JsonPrimitive)?.content
            if (message != null) into += "$path: $message"
        }
        element.forEach { (key, value) -> if (key != "_errors") collectErrors(value, if (path.isEmpty()) key else "$path.$key", into) }
    }

    private fun request(
        method: String,
        suffix: String,
        query: List<Pair<String, String>>,
        message: DiscordMessage?,
        extra: Map<String, String>,
    ): DiscordHttpRequest {
        val queryText = if (query.isEmpty()) "" else query.joinToString("&", prefix = "?") { (key, value) -> "$key=${encode(value)}" }
        val uri = URI.create("${settings.apiBase.toString().trimEnd('/')}/webhooks/$id/${token.reveal()}$suffix$queryText")
        val headers = mutableListOf("User-Agent" to USER_AGENT)
        if (message == null) return DiscordHttpRequest(method, uri, headers)
        val json = DiscordJson.message(message, extra).toString()
        if (message.attachments.isEmpty()) {
            headers += "Content-Type" to "application/json"
            return DiscordHttpRequest(method, uri, headers, json.toByteArray(Charsets.UTF_8))
        }
        val boundary = "sculk-${UUID.randomUUID()}"
        headers += "Content-Type" to "multipart/form-data; boundary=$boundary"
        return DiscordHttpRequest(method, uri, headers, multipart(boundary, json, message.attachments))
    }

    private fun multipart(boundary: String, json: String, files: List<DiscordAttachment>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun line(text: String) = out.write("$text\r\n".toByteArray(Charsets.UTF_8))
        line("--$boundary")
        line("Content-Disposition: form-data; name=\"payload_json\"")
        line("Content-Type: application/json")
        line("")
        line(json)
        files.forEachIndexed { index, file ->
            line("--$boundary")
            line("Content-Disposition: form-data; name=\"files[$index]\"; filename=\"${file.name.replace("\"", "%22")}\"")
            line("Content-Type: application/octet-stream")
            line("")
            out.write(file.raw())
            line("")
        }
        line("--$boundary--")
        return out.toByteArray()
    }

    private fun redact(text: String): String = text.replace(token.reveal(), Secret.REDACTED)

    @SculkExperimental
    public companion object {
        private const val USER_AGENT = "DiscordBot (https://github.com/SculkStudios/sculk-studio, 6)"
        private const val UNKNOWN_WEBHOOK = 10015
        private const val MAX_ERRORS_SHOWN = 5
        private val RETRY_BASE = 1000.milliseconds
        private const val JITTER_FLOOR = 0.5
        private val JSON = Json { ignoreUnknownKeys = true }
        private val URL = Regex(
            "https://(?:(?:ptb|canary)\\.)?discord(?:app)?\\.com/api(?:/v\\d{1,2})?/webhooks/(\\d{1,20})/([A-Za-z0-9_-]{1,128})/?(?:\\?.*)?",
        )

        /**
         * The webhook a URL copied from Discord names, such as
         * `https://discord.com/api/webhooks/<id>/<token>`. The URL is a [Secret]: whoever has it can
         * post in the channel. Fails with [DiscordFailure.InvalidWebhookUrl] for anything else.
         */
        public fun parse(
            url: Secret,
            settings: WebhookSettings = WebhookSettings(),
            http: DiscordHttp = DiscordHttp.jdk(),
        ): SculkResult<DiscordWebhook> {
            val match = URL.matchEntire(url.reveal().trim()) ?: return DiscordFailure.InvalidWebhookUrl()
            val id = Snowflake.parseOrNull(match.groupValues[1]) ?: return DiscordFailure.InvalidWebhookUrl()
            return SculkResult.success(DiscordWebhook(id, Secret(match.groupValues[2]), settings, http))
        }

        /** The webhook [id] with [token], as Discord's API returns them for an application-owned webhook. */
        public fun of(
            id: Snowflake,
            token: Secret,
            settings: WebhookSettings = WebhookSettings(),
            http: DiscordHttp = DiscordHttp.jdk(),
        ): DiscordWebhook {
            require(token.reveal().matches(Regex("[A-Za-z0-9_-]{1,128}"))) { "A webhook token is letters, digits, '_' and '-'." }
            return DiscordWebhook(id, token, settings, http)
        }

        private fun parse(text: String): JsonElement? = try {
            if (text.isBlank()) null else JSON.parseToJsonElement(text)
        } catch (_: IllegalArgumentException) {
            null
        }

        // Discord sends fractional seconds; a value past an hour is treated as an hour so it still compares sanely.
        private fun secondsOf(value: Double): Duration =
            if (value.isNaN() || value < 0) Duration.ZERO else ceil(value.coerceAtMost(3600.0) * 1000).toLong().milliseconds

        private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8)
    }
}
