package studio.sculk.web

import studio.sculk.annotation.SculkExperimental
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/** What a response carries. */
@SculkExperimental
public sealed class WebBody {
    /** The length in bytes. */
    public abstract val size: Long

    @SculkExperimental
    public data object Empty : WebBody() {
        override val size: Long get() = 0
    }

    /** Bytes held in memory. [bytes] returns a copy. */
    @SculkExperimental
    public class Bytes internal constructor(internal val content: ByteArray) : WebBody() {
        override val size: Long get() = content.size.toLong()

        public fun bytes(): ByteArray = content.copyOf()
    }

    /** A regular file streamed by the engine; [size] was read when the response was made. */
    @SculkExperimental
    public class File internal constructor(public val path: Path, override val size: Long) : WebBody()
}

/**
 * A response: a status, an optional content type and entity tag, extra headers, and a body. Build
 * one with the factories below; [withHeader] adds headers. The framing headers (`Content-Length`,
 * `Content-Type`, `Transfer-Encoding`, `Connection`, `ETag`) are the engine's or a factory's to set
 * and are refused there.
 *
 * A `GET` response with an [etag] is answered with 304 and no body when the request's
 * `If-None-Match` names it, so a client that already holds the content downloads nothing.
 */
@SculkExperimental
public class WebResponse private constructor(
    public val status: Int,
    public val contentType: String?,
    public val etag: String?,
    public val headers: List<Pair<String, String>>,
    public val body: WebBody,
) {
    init {
        require(status in 100..599) { "An HTTP status is between 100 and 599, not $status." }
    }

    /** This response with header [name] added. */
    public fun withHeader(name: String, value: String): WebResponse {
        WebHeaders.requireValid(name, value)
        require(name.lowercase() !in FRAMING) { "$name is set by the engine or a factory, not by withHeader." }
        return WebResponse(status, contentType, etag, headers + (name to value), body)
    }

    internal fun withoutBody(status: Int = this.status): WebResponse = WebResponse(status, null, etag, headers, WebBody.Empty)

    override fun toString(): String = "WebResponse($status, ${contentType ?: "no content type"}, ${body.size} bytes)"

    @SculkExperimental
    public companion object {
        public const val TEXT: String = "text/plain; charset=utf-8"
        public const val JSON: String = "application/json"
        public const val OCTETS: String = "application/octet-stream"

        private val FRAMING = setOf("content-length", "content-type", "transfer-encoding", "connection", "etag")

        /** A UTF-8 plain-text response. */
        public fun text(text: String, status: Int = 200): WebResponse = bytes(text.toByteArray(Charsets.UTF_8), TEXT, status)

        /** [json], already encoded, as `application/json`. */
        public fun json(json: String, status: Int = 200): WebResponse = bytes(json.toByteArray(Charsets.UTF_8), JSON, status)

        /** [bytes] (copied) as [contentType], with an optional entity tag such as [ETag.sha1]. */
        public fun bytes(bytes: ByteArray, contentType: String = OCTETS, status: Int = 200, etag: String? = null): WebResponse {
            etag?.let(ETag::requireValid)
            return WebResponse(status, contentType, etag, emptyList(), WebBody.Bytes(bytes.copyOf()))
        }

        /** A response with no body. */
        public fun status(status: Int): WebResponse = WebResponse(status, null, null, emptyList(), WebBody.Empty)

        /**
         * The regular file at [path], streamed, as [contentType] (guessed from the extension when
         * null), with a weak entity tag from its size and modification time. Reads the file system;
         * call it off any game thread. For a path from a request, resolve it through [FileRoot] first.
         */
        public fun file(path: Path, contentType: String? = null): WebResponse {
            require(Files.isRegularFile(path)) { "$path is not a regular file." }
            val size = Files.size(path)
            val modified = Files.getLastModifiedTime(path).toMillis()
            val etag = "W/\"${size.toString(RADIX)}-${modified.toString(RADIX)}\""
            return WebResponse(
                200,
                contentType ?: ContentTypes.guess(path.fileName.toString()),
                etag,
                emptyList(),
                WebBody.File(path, size),
            )
        }

        private const val RADIX = 16
    }
}

/** Entity tags. */
@SculkExperimental
public object ETag {
    private val VALID = Regex("""(W/)?"[\x21\x23-\x7E]*"""")

    /** A strong tag from the SHA-1 of [bytes], the hash Minecraft checks a resource pack against. */
    public fun sha1(bytes: ByteArray): String = "\"${hex(MessageDigest.getInstance("SHA-1").digest(bytes))}\""

    /** Lower-case hex of [bytes]. */
    public fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    /** Throws [IllegalArgumentException] unless [tag] is a quoted entity tag, optionally weak. */
    public fun requireValid(tag: String) {
        require(VALID.matches(tag)) { "'$tag' is not an entity tag; quote it, as in \"abc\"." }
    }

    /** Whether an `If-None-Match` value names [tag], compared weakly as RFC 9110 requires for this header. */
    internal fun matches(ifNoneMatch: String, tag: String): Boolean {
        if (ifNoneMatch.trim() == "*") return true
        val opaque = tag.removePrefix("W/")
        return ifNoneMatch.split(',').any { it.trim().removePrefix("W/") == opaque }
    }
}

internal object ContentTypes {
    private val BY_EXTENSION = mapOf(
        "zip" to "application/zip",
        "json" to "application/json",
        "mcmeta" to "application/json",
        "txt" to "text/plain; charset=utf-8",
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "gif" to "image/gif",
        "webp" to "image/webp",
        "ogg" to "audio/ogg",
        "css" to "text/css; charset=utf-8",
        "js" to "text/javascript; charset=utf-8",
        "html" to "text/html; charset=utf-8",
    )

    fun guess(fileName: String): String = BY_EXTENSION[fileName.substringAfterLast('.', "").lowercase()] ?: WebResponse.OCTETS
}
