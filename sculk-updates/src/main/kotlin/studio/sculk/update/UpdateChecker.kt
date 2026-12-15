package studio.sculk.update

import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.http.BoundedBody
import studio.sculk.time.SculkClock
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/** Asks a release source whether a newer version than the running one is published. */
@SculkExperimental
public interface UpdateChecker {
    /** The version this server runs. */
    public val current: String

    /** The last answer, without asking again; null before the first successful check. */
    public val last: UpdateStatus?

    /**
     * Why the last check failed, such as a timeout or an HTTP error; null before the first check and after any check
     * that succeeded. For a doctor or a status command that says why no answer is fresh.
     */
    public val lastFailure: SculkFailure? get() = null

    /**
     * The newest answer: the cached one while it is younger than the cache time, otherwise the source's. Suspends
     * without blocking a thread and gives up after the timeout.
     */
    public suspend fun check(): SculkResult<UpdateStatus>

    @SculkExperimental
    public companion object {
        /**
         * A checker that reads [source] over HTTP for a plugin running [current], caching an answer for [cacheFor]
         * and giving up on a request after [requestTimeout].
         */
        public fun http(
            source: UpdateSource,
            current: String,
            cacheFor: Duration = 6.hours,
            requestTimeout: Duration = 10.seconds,
            clock: SculkClock = SculkClock.SYSTEM,
        ): UpdateChecker = HttpUpdateChecker(source, current, cacheFor, requestTimeout, clock)
    }
}

/** A check that could not finish: the source answered with an error or something unreadable. */
@SculkExperimental
public class UpdateCheckFailed(public val service: String, public val reason: String) : SculkFailure() {
    override val message: String get() = "Could not check $service for updates: $reason."
}

internal class HttpUpdateChecker(
    private val source: UpdateSource,
    override val current: String,
    private val cacheFor: Duration,
    private val timeout: Duration,
    private val clock: SculkClock,
) : UpdateChecker {
    private val mutex = Mutex()

    @Volatile
    private var cached: Pair<UpdateStatus, Long>? = null

    @Volatile
    override var lastFailure: SculkFailure? = null
        private set

    override val last: UpdateStatus? get() = cached?.first

    override suspend fun check(): SculkResult<UpdateStatus> = mutex.withLock {
        cached?.let { (status, at) ->
            if (clock.monotonicNanos() - at < cacheFor.inWholeNanoseconds) return@withLock SculkResult.success(status)
        }
        val result = withTimeoutOrNull(timeout) { fetch() } ?: SculkFailure.Timeout("Checking ${source.service} for updates", timeout)
        when (result) {
            is SculkResult.Success -> {
                cached = result.value to clock.monotonicNanos()
                lastFailure = null
            }

            is SculkFailure -> lastFailure = result
        }
        result
    }

    private suspend fun fetch(): SculkResult<UpdateStatus> {
        val request = HttpRequest.newBuilder(URI.create(source.endpoint))
            .timeout(timeout.toJavaDuration())
            .header("User-Agent", USER_AGENT)
            .header("Accept", accept(source))
            .GET()
            .build()
        val response = try {
            CLIENT.sendAsync(request, BoundedBody.text(MAX_BODY_BYTES)).await()
        } catch (failure: java.io.IOException) {
            return UpdateCheckFailed(source.service, failure.message ?: failure::class.java.simpleName)
        }
        if (response.statusCode() != OK) return UpdateCheckFailed(source.service, "HTTP ${response.statusCode()}")
        val release = parse(response.body()) ?: return UpdateCheckFailed(source.service, "no published version found")
        val newer = PluginVersion.parse(release.latest) > PluginVersion.parse(current)
        return SculkResult.success(
            if (newer) {
                UpdateStatus.Available(current, release.latest, release.page, release.fields)
            } else {
                UpdateStatus.UpToDate(current, release.fields)
            },
        )
    }

    /** The newest version, its page and any extra fields read, or null when the source lists none. */
    private fun parse(body: String): Release? = when (source) {
        is UpdateSource.Hangar -> body.trim().removeSurrounding("\"").takeIf { it.isNotEmpty() }?.let { Release(it, source.page) }

        is UpdateSource.Modrinth -> (json(body) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            .filter { version -> version.string("version_type") in source.types }
            .filter { version -> source.loaders.isEmpty() || version.strings("loaders").any { it in source.loaders } }
            .maxByOrNull { version -> version.string("date_published").orEmpty() }
            ?.string("version_number")
            ?.let { Release(it, source.page) }

        is UpdateSource.GitHub -> (json(body) as? JsonObject)?.let { release ->
            release.string("tag_name")?.let { Release(it, release.string("html_url") ?: source.page) }
        }

        is UpdateSource.Json -> json(body)?.let { document ->
            val page = source.pageField?.let { field -> document.at(field) }?.takeIf(::isWebAddress) ?: source.page
            val fields = source.extraFields.mapNotNull { field -> document.at(field)?.let { field to it } }.toMap()
            document.at(source.versionField)?.let { Release(it, page, fields) }
        }

        is UpdateSource.PlainText -> body.trim().takeIf { it.isNotEmpty() && it.length <= MAX_VERSION_LENGTH && '\n' !in it }
            ?.let { Release(it, source.page) }
    }

    private class Release(val latest: String, val page: String, val fields: Map<String, String> = emptyMap())

    private fun accept(source: UpdateSource): String = when (source) {
        is UpdateSource.GitHub -> "application/vnd.github+json"
        is UpdateSource.PlainText -> "text/plain"
        else -> "application/json"
    }

    /** The text at a dotted [path], a number stepping into a list; null when the path leads nowhere or to no text. */
    private fun JsonElement.at(path: String): String? {
        var current: JsonElement? = this
        for (segment in path.split('.')) {
            current = when (val node = current) {
                is JsonObject -> node[segment]
                is JsonArray -> segment.toIntOrNull()?.let(node::getOrNull)
                else -> null
            }
        }
        return (current as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_VERSION_LENGTH }
    }

    // A page from a document is shown to staff as a link; only a web address is one.
    private fun isWebAddress(text: String): Boolean = runCatching { URI(text) }.getOrNull()?.let { uri ->
        uri.scheme in setOf("http", "https") && !uri.host.isNullOrEmpty()
    } ?: false

    private fun json(body: String): JsonElement? = runCatching { Json.parseToJsonElement(body) }.getOrNull()

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.strings(key: String): List<String> =
        (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    private companion object {
        const val OK = 200
        const val USER_AGENT = "sculk-updates (+https://docs.sculk.studio)"

        // A release listing is a few hundred kilobytes at most; a source answering more is broken or hostile.
        const val MAX_BODY_BYTES = 4L * 1024 * 1024

        // Versions and pages are shown in chat; a document with longer ones is not what the author published.
        const val MAX_VERSION_LENGTH = 2048

        // One client for every checker: it owns a thread pool, and a check runs a few times a day.
        val CLIENT: HttpClient = HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build()
    }
}
