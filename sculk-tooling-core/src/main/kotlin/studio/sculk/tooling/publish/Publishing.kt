package studio.sculk.tooling.publish

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.tooling.MinecraftVersions
import studio.sculk.tooling.pack.JsonReader
import studio.sculk.tooling.pack.PackFormats
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.UUID

/** How stable a published version is: Modrinth's version type and the Hangar channel it goes to by default. */
@SculkExperimental
public enum class ReleaseChannel(internal val modrinth: String, internal val hangar: String) {
    /** A stable release. */
    RELEASE("release", "Release"),

    /** A pre-release for testers. */
    BETA("beta", "Beta"),

    /** An early build that may be broken. */
    ALPHA("alpha", "Alpha"),
}

/** One version of a plugin to publish: [file] with its [version], [changelog] in Markdown and the game versions it runs on. */
@SculkInternal
public data class Release(
    val version: String,
    val name: String,
    val changelog: String,
    val channel: ReleaseChannel,
    val gameVersions: List<String>,
    val file: Path,
)

/** A Modrinth project to publish to. [loaders] are Modrinth loader ids: `paper`, `folia`, `velocity`. */
@SculkInternal
public data class ModrinthTarget(val apiUrl: String, val projectId: String, val loaders: List<String>, val featured: Boolean)

/** A Hangar project to publish to. [platform] is `PAPER` or `VELOCITY`; [projectId] is the project's slug or id. */
@SculkInternal
public data class HangarTarget(
    val apiUrl: String,
    val projectId: String,
    val platform: String,
    val platformVersions: List<String>,
    val channel: String,
)

/** The service refused or could not be reached. [message] never holds the token. */
@SculkInternal
public class PublishFailure(public val service: String, public val status: Int?, public val detail: String) : SculkFailure() {
    override val message: String
        get() = if (status == null) "$service could not be reached: $detail" else "$service refused the upload (HTTP $status): $detail"
    override val hint: String?
        get() = if (status == 401 || status == 403) "Check that the token is valid and may upload to this project." else null
}

/**
 * Uploads releases to Modrinth (`POST /v2/version`) and Hangar (`POST /api/v1/authenticate`, then
 * `POST /api/v1/projects/{id}/upload`) over the JDK client, and checks that a token was not committed (ADR-0060).
 */
@SculkInternal
public object Publishing {
    public const val MODRINTH_API: String = "https://api.modrinth.com/v2"
    public const val HANGAR_API: String = "https://hangar.papermc.io/api/v1"
    private val CONNECT_TIMEOUT: Duration = Duration.ofSeconds(30)
    private val UPLOAD_TIMEOUT: Duration = Duration.ofMinutes(5)
    private const val MAX_DETAIL = 500

    /** The anchors from [apiVersion] to the newest, the versions Sculk is tested on that the plugin claims. */
    public fun gameVersions(apiVersion: String): List<String> =
        PackFormats.ANCHORS.keys.filter { MinecraftVersions.compare(it, apiVersion) >= 0 }
            .ifEmpty { listOf(PackFormats.ANCHORS.keys.last()) }

    /** The `data` part Modrinth reads. */
    public fun modrinthMetadata(release: Release, target: ModrinthTarget): String = Json.obj(
        "name" to release.name,
        "version_number" to release.version,
        "changelog" to release.changelog,
        "dependencies" to emptyList<Any>(),
        "game_versions" to release.gameVersions,
        "version_type" to release.channel.modrinth,
        "loaders" to target.loaders,
        "featured" to target.featured,
        "project_id" to target.projectId,
        "file_parts" to listOf("file"),
        "primary_file" to "file",
    )

    /** The `versionUpload` part Hangar reads. */
    public fun hangarMetadata(release: Release, target: HangarTarget): String = Json.obj(
        "version" to release.version,
        "pluginDependencies" to mapOf(target.platform to emptyList<Any>()),
        "platformDependencies" to mapOf(target.platform to target.platformVersions),
        "description" to release.changelog,
        "files" to listOf(mapOf("platforms" to listOf(target.platform))),
        "channel" to target.channel,
    )

    /** The files among [candidates] that contain [token]; a token in a committed file is already leaked. */
    public fun filesHolding(token: String, candidates: Collection<Path>): List<Path> =
        if (token.isBlank()) emptyList() else candidates.filter { Files.isRegularFile(it) && Files.readString(it).contains(token) }

    /** Uploads [release] to Modrinth; succeeds with the new version's id. */
    public fun publishModrinth(
        release: Release,
        target: ModrinthTarget,
        token: String,
        userAgent: String,
        client: HttpClient = client(),
    ): SculkResult<String> {
        val body = Multipart()
            .part("data", null, "application/json", modrinthMetadata(release, target).toByteArray())
            .part("file", release.file.fileName.toString(), "application/java-archive", Files.readAllBytes(release.file))
        val request = HttpRequest.newBuilder(URI.create("${target.apiUrl.trimEnd('/')}/version"))
            .timeout(UPLOAD_TIMEOUT)
            .header("Authorization", token)
            .header("User-Agent", userAgent)
            .header("Content-Type", body.contentType)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body.bytes()))
            .build()
        return send("Modrinth", client, request, token) { json -> json["id"] as? String }
    }

    /** Exchanges [apiKey] for a session, then uploads [release] to Hangar; succeeds with the version's URL. */
    public fun publishHangar(
        release: Release,
        target: HangarTarget,
        apiKey: String,
        userAgent: String,
        client: HttpClient = client(),
    ): SculkResult<String> {
        val api = target.apiUrl.trimEnd('/')
        val authenticate = HttpRequest.newBuilder(URI.create("$api/authenticate?apiKey=${URLEncoder.encode(apiKey, Charsets.UTF_8)}"))
            .timeout(CONNECT_TIMEOUT)
            .header("User-Agent", userAgent)
            .POST(HttpRequest.BodyPublishers.noBody())
            .build()
        val session = when (val result = send("Hangar", client, authenticate, apiKey) { json -> json["token"] as? String }) {
            is SculkResult.Success -> result.value
            is SculkFailure -> return result
        }
        val body = Multipart()
            .part("versionUpload", null, "application/json", hangarMetadata(release, target).toByteArray())
            .part("files", release.file.fileName.toString(), "application/java-archive", Files.readAllBytes(release.file))
        val project = URLEncoder.encode(target.projectId, Charsets.UTF_8)
        val upload = HttpRequest.newBuilder(URI.create("$api/projects/$project/upload"))
            .timeout(UPLOAD_TIMEOUT)
            .header("Authorization", session)
            .header("User-Agent", userAgent)
            .header("Content-Type", body.contentType)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body.bytes()))
            .build()
        return send("Hangar", client, upload, apiKey) { json -> json["url"] as? String }
    }

    private fun client(): HttpClient =
        HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).followRedirects(HttpClient.Redirect.NORMAL).build()

    private fun send(
        service: String,
        client: HttpClient,
        request: HttpRequest,
        secret: String,
        read: (Map<*, *>) -> String?,
    ): SculkResult<String> {
        val response = try {
            client.send(request, HttpResponse.BodyHandlers.ofString())
        } catch (failure: java.io.IOException) {
            return PublishFailure(service, null, failure.message.orEmpty().redact(secret))
        }
        val text = response.body().orEmpty().redact(secret)
        if (response.statusCode() !in SUCCESS) return PublishFailure(service, response.statusCode(), text.take(MAX_DETAIL))
        val json = runCatching { JsonReader.parse(text) }.getOrNull() as? Map<*, *>
        val value = json?.let(read)
            ?: return PublishFailure(service, response.statusCode(), "unexpected response: ${text.take(MAX_DETAIL)}")
        return SculkResult.success(value)
    }

    private fun String.redact(secret: String): String = if (secret.isBlank()) this else replace(secret, "***")

    private val SUCCESS = 200..299
}

/** A `multipart/form-data` body. */
private class Multipart {
    private val boundary = "sculk-" + UUID.randomUUID().toString().replace("-", "")
    private val out = java.io.ByteArrayOutputStream()

    val contentType: String get() = "multipart/form-data; boundary=$boundary"

    fun part(name: String, fileName: String?, type: String, bytes: ByteArray): Multipart {
        val disposition = "form-data; name=\"$name\"" + (fileName?.let { "; filename=\"${it.replace("\"", "")}\"" } ?: "")
        out.write("--$boundary\r\nContent-Disposition: $disposition\r\nContent-Type: $type\r\n\r\n".toByteArray())
        out.write(bytes)
        out.write("\r\n".toByteArray())
        return this
    }

    fun bytes(): ByteArray = out.toByteArray() + "--$boundary--\r\n".toByteArray()
}

/** Writes the few JSON shapes the upload metadata needs: strings, booleans, lists and maps. */
internal object Json {
    fun obj(vararg entries: Pair<String, Any>): String = value(linkedMapOf(*entries))

    fun value(node: Any?): String = when (node) {
        null -> "null"
        is String -> string(node)
        is Boolean, is Int, is Long -> node.toString()
        is Map<*, *> -> node.entries.joinToString(",", "{", "}") { (key, item) -> string(key.toString()) + ":" + value(item) }
        is Iterable<*> -> node.joinToString(",", "[", "]") { value(it) }
        else -> error("No JSON form for ${node::class}")
    }

    private fun string(text: String): String = buildString {
        append('"')
        text.forEach { char ->
            when {
                char == '"' -> append("\\\"")
                char == '\\' -> append("\\\\")
                char == '\n' -> append("\\n")
                char == '\r' -> append("\\r")
                char == '\t' -> append("\\t")
                char < ' ' -> append("\\u%04x".format(char.code))
                else -> append(char)
            }
        }
        append('"')
    }
}
