package studio.sculk.profile

import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.http.BoundedBody
import studio.sculk.time.SculkClock
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/** Mojang's three profile endpoints, read with the JDK client without blocking a thread. */
internal class MojangApi(
    private val settings: ProfileSettings,
    private val clock: SculkClock,
    private val pause: suspend (Duration) -> Unit = { delay(it) },
) {
    // Monotonic nanos may be negative, so "never blocked" is a sentinel rather than a time in the past.
    private val blockedUntil = AtomicLong(NOT_BLOCKED)
    private val backoff = AtomicLong(0)

    /** The UUID of [name], already lower-case; null when no account has it. */
    suspend fun id(name: String): SculkResult<UUID?> {
        val what = "the name $name"
        return request<UUID?>(what, get("${settings.apiUrl}/users/profiles/minecraft/$name")) { body ->
            val id = body?.let { (json(it) as? JsonObject)?.uuid() ?: return@request unreadable(what) }
            SculkResult.success(id)
        }
    }

    /** The UUIDs of [names], already lower-case, ten to a request; a name no account has maps to null. */
    suspend fun ids(names: Set<String>): SculkResult<Map<String, UUID?>> {
        val found = HashMap<String, UUID?>(names.size)
        for (chunk in names.chunked(BULK_LIMIT)) {
            val what = "the names ${chunk.joinToString(", ")}"
            val post = HttpRequest.newBuilder(URI.create("${settings.apiUrl}/profiles/minecraft"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonArray(chunk.map(::JsonPrimitive)).toString()))
            val answer = request(what, post) { body ->
                val array = body?.let { json(it) as? JsonArray } ?: return@request unreadable(what)
                val entries = array.mapNotNull { it as? JsonObject }
                SculkResult.success(entries.mapNotNull { entry -> entry.string("name")?.let { it to entry.uuid() } })
            }
            when (answer) {
                is SculkResult.Success -> answer.value.forEach { (name, id) -> if (id != null) found[name.lowercase(Locale.ROOT)] = id }
                is SculkFailure -> return answer
            }
        }
        names.forEach { found.putIfAbsent(it, null) }
        return SculkResult.success(found)
    }

    /** The account [id] with its signed textures; null when there is none. */
    suspend fun profile(id: UUID): SculkResult<MojangProfile?> {
        val what = "the account $id"
        val path = "${settings.sessionUrl}/session/minecraft/profile/${id.toString().replace("-", "")}?unsigned=false"
        return request<MojangProfile?>(what, get(path)) { body ->
            if (body == null) return@request SculkResult.success(null)
            val profile = json(body) as? JsonObject ?: return@request unreadable(what)
            val name = profile.string("name")
            val uuid = profile.uuid()
            if (name == null || uuid == null) return@request unreadable(what)
            val textures = (profile["properties"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                .firstOrNull { it.string("name") == "textures" }
                ?.let { property -> property.string("value")?.let { SkinTextures(it, property.string("signature")) } }
            SculkResult.success(MojangProfile(uuid, name, textures))
        }
    }

    private fun get(url: String): HttpRequest.Builder = HttpRequest.newBuilder(URI.create(url)).GET()

    /**
     * Sends [request] and reads a 200 body through [read], or null for 204 and 404, which is how Mojang
     * says nobody has that name or UUID. Waits out a rate limit within [ProfileSettings.maxRateLimitWait]
     * and retries, all within [ProfileSettings.requestTimeout].
     */
    private suspend fun <T> request(what: String, request: HttpRequest.Builder, read: (String?) -> SculkResult<T>): SculkResult<T> {
        val built = request.timeout(settings.requestTimeout.toJavaDuration())
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()
        return withTimeoutOrNull(settings.requestTimeout) {
            var allowance = settings.maxRateLimitWait
            repeat(MAX_ATTEMPTS) {
                // Extensions and subsequent 429s share the same wait budget for this lookup.
                while (true) {
                    val wait = remainingBlock() ?: break
                    if (wait > allowance) {
                        return@withTimeoutOrNull ProfileLookupFailed(what, "Mojang is limiting this server's requests", wait)
                    }
                    val start = clock.monotonicNanos()
                    pause(wait)
                    allowance -= (clock.monotonicNanos() - start).nanoseconds
                }
                val response = try {
                    CLIENT.sendAsync(built, BoundedBody.text(MAX_BODY_BYTES)).await()
                } catch (failure: IOException) {
                    return@withTimeoutOrNull ProfileLookupFailed(what, failure.message ?: failure::class.java.simpleName)
                }
                when (response.statusCode()) {
                    OK -> {
                        backoff.set(0)
                        return@withTimeoutOrNull read(response.body())
                    }

                    NO_CONTENT, NOT_FOUND -> return@withTimeoutOrNull read(null)

                    TOO_MANY_REQUESTS -> limited(response)

                    else -> return@withTimeoutOrNull ProfileLookupFailed(what, "HTTP ${response.statusCode()}")
                }
            }
            ProfileLookupFailed(what, "Mojang kept answering HTTP 429", remainingBlock())
        } ?: SculkFailure.Timeout("Looking up $what at Mojang", settings.requestTimeout)
    }

    private fun remainingBlock(): Duration? {
        val until = blockedUntil.get()
        if (until == NOT_BLOCKED) return null
        val left = until - clock.monotonicNanos()
        return if (left > 0) left.nanoseconds else null
    }

    /** Blocks every lookup for the time Mojang asks, or a doubling backoff from a second up to a minute. */
    private fun limited(response: HttpResponse<String>) {
        val asked = response.headers().firstValue("Retry-After").orElse(null)?.trim()?.toLongOrNull()?.takeIf { it in 0..MAX_RETRY_AFTER }
        val next = asked?.seconds ?: backoff.updateAndGet { previous ->
            if (previous == 0L) FIRST_BACKOFF.inWholeNanoseconds else minOf(previous * 2, MAX_BACKOFF.inWholeNanoseconds)
        }.nanoseconds
        val until = clock.monotonicNanos() + next.inWholeNanoseconds
        blockedUntil.updateAndGet { if (it == NOT_BLOCKED || until - it > 0) until else it }
    }

    private fun unreadable(what: String): SculkFailure = ProfileLookupFailed(what, "Mojang's answer was not the profile JSON expected")

    private fun json(body: String): JsonElement? = runCatching { Json.parseToJsonElement(body) }.getOrNull()

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.uuid(): UUID? = string("id")?.let(::parseUuid)

    companion object {
        const val USER_AGENT = "sculk-profiles (+https://docs.sculk.studio)"
        private const val OK = 200
        private const val NO_CONTENT = 204
        private const val NOT_FOUND = 404
        private const val TOO_MANY_REQUESTS = 429
        private const val BULK_LIMIT = 10
        private const val MAX_ATTEMPTS = 3
        private const val NOT_BLOCKED = Long.MIN_VALUE
        private const val MAX_RETRY_AFTER = 3600L
        private val FIRST_BACKOFF = 1.seconds
        private val MAX_BACKOFF = 1.minutes

        // A profile is under a kilobyte and a bulk answer ten of them; anything far larger is broken or hostile.
        private const val MAX_BODY_BYTES = 64L * 1024

        // One client for every Profiles: it owns a thread pool.
        private val CLIENT: HttpClient = HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build()

        /** A UUID with or without dashes, or null. */
        fun parseUuid(text: String): UUID? {
            val dashed = if (text.length == 32) {
                "${text.take(8)}-${text.substring(8, 12)}-${text.substring(12, 16)}-${text.substring(16, 20)}-${text.substring(20)}"
            } else {
                text
            }
            return if (dashed.length == 36) runCatching { UUID.fromString(dashed) }.getOrNull() else null
        }
    }
}
