package studio.sculk.connection

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A cookie's identity, `namespace:name`, and how its value is written to and read from bytes.
 *
 * A cookie lives on the client, which can read, change, replay or invent it. A plain codec such as
 * [CookieCodec.utf8] reads back whatever the client sends; use [CookieSigner.signed] for anything
 * that grants access, money, rank or identity, so a value the server did not issue is refused.
 */
@SculkExperimental
public class CookieKey<T : Any> private constructor(
    public val namespace: String,
    public val name: String,
    public val codec: CookieCodec<T>,
) {
    /** `namespace:name`, as the client stores it. */
    public val asString: String get() = "$namespace:$name"

    override fun toString(): String = "CookieKey($asString)"

    @SculkExperimental
    public companion object {
        private val NAMESPACE = Regex("[a-z0-9_.-]+")
        private val NAME = Regex("[a-z0-9_./-]+")

        /**
         * The key `namespace:name`. Both parts follow Minecraft's resource location rules: lower-case
         * letters, digits, `_`, `-`, `.`, and `/` in [name]. Anything else throws, since keys come from code.
         */
        public fun <T : Any> of(namespace: String, name: String, codec: CookieCodec<T>): CookieKey<T> {
            require(NAMESPACE.matches(namespace)) { "Cookie namespace '$namespace' must match ${NAMESPACE.pattern}." }
            require(NAME.matches(name)) { "Cookie name '$name' must match ${NAME.pattern}." }
            return CookieKey(namespace, name, codec)
        }

        /**
         * The namespace a plugin's own cookies live under: [pluginName] lower-cased with every character
         * a namespace cannot hold replaced by `_`, so two plugins never write each other's keys by accident.
         */
        public fun namespaceOf(pluginName: String): String {
            val lower = pluginName.lowercase()
            val cleaned = lower.map { if ((it.isLetterOrDigit() && it.code < 128) || it in "_.-") it else '_' }.joinToString("")
            return cleaned.ifEmpty { "plugin" }
        }
    }
}

/**
 * Writes a cookie value to bytes and reads it back. [decode] receives bytes from the client, which
 * may be anything: it returns [SculkFailure.InvalidInput] for bytes it cannot accept and never throws.
 */
@SculkExperimental
public interface CookieCodec<T : Any> {
    /** The bytes stored for [value] under [key], the `namespace:name` string. */
    public fun encode(key: String, value: T): ByteArray

    /** The value [bytes] hold under [key], or a failure saying why they are refused. */
    public fun decode(key: String, bytes: ByteArray): SculkResult<T>

    @SculkExperimental
    public companion object {
        /** Bytes as they are. Unsigned: the client controls them. */
        public val bytes: CookieCodec<ByteArray> = object : CookieCodec<ByteArray> {
            override fun encode(key: String, value: ByteArray): ByteArray = value.copyOf()

            override fun decode(key: String, bytes: ByteArray): SculkResult<ByteArray> = SculkResult.success(bytes.copyOf())
        }

        /** UTF-8 text. Unsigned: the client controls it. Malformed UTF-8 is refused. */
        public val utf8: CookieCodec<String> = object : CookieCodec<String> {
            override fun encode(key: String, value: String): ByteArray = value.toByteArray(Charsets.UTF_8)

            override fun decode(key: String, bytes: ByteArray): SculkResult<String> {
                val decoder = Charsets.UTF_8.newDecoder()
                return try {
                    SculkResult.success(decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString())
                } catch (malformed: java.nio.charset.CharacterCodingException) {
                    SculkFailure.InvalidInput("cookie $key", "UTF-8 text", "${bytes.size} bytes that are not UTF-8")
                }
            }
        }
    }
}

/**
 * Cookies of connected players: stored on their client, read back from it. Every read is a round trip
 * to the client; a client that does not answer within the timeout fails the read with
 * [SculkFailure.Timeout]. A client that has no cookie under the key answers null.
 *
 * Context: any. Nothing here touches the world; reads suspend without blocking a thread.
 */
@SculkExperimental
public interface Cookies {
    /** The key [name] in this plugin's own namespace ([CookieKey.namespaceOf]). */
    public fun <T : Any> key(name: String, codec: CookieCodec<T>): CookieKey<T>

    /**
     * Stores [value] under [key] on the client of [playerId]. Fails with [SculkFailure.InvalidInput]
     * when the encoded value is above [MAX_PAYLOAD] bytes, and with [SculkFailure.InvalidInput] when
     * the player is not connected.
     */
    public fun <T : Any> store(playerId: UUID, key: CookieKey<T>, value: T): SculkResult<Unit>

    /**
     * Asks the client of [playerId] for [key]: null when it has none, the decoded value, or the codec's
     * failure when the bytes are refused (forged, tampered with, expired).
     */
    public suspend fun <T : Any> read(playerId: UUID, key: CookieKey<T>, timeout: Duration = DEFAULT_TIMEOUT): SculkResult<T?>

    @SculkExperimental
    public companion object {
        /** The largest payload the vanilla client stores and the vanilla server accepts: 5 KiB. */
        public const val MAX_PAYLOAD: Int = 5 * 1024

        /** How long a read waits for the client by default. */
        public val DEFAULT_TIMEOUT: Duration = 5.seconds
    }
}

/** [value] encoded for this key, or [SculkFailure.InvalidInput] when it is above the vanilla limit. */
@SculkExperimental
public fun <T : Any> CookieKey<T>.encodeChecked(value: T): SculkResult<ByteArray> {
    val bytes = codec.encode(asString, value)
    return if (bytes.size > Cookies.MAX_PAYLOAD) {
        SculkFailure.InvalidInput("cookie $asString", "at most ${Cookies.MAX_PAYLOAD} bytes", "${bytes.size} bytes")
    } else {
        SculkResult.success(bytes)
    }
}

/** What the client sent for this key: null for none, else the decoded value or the codec's refusal. */
@SculkExperimental
public fun <T : Any> CookieKey<T>.decodeReceived(bytes: ByteArray?): SculkResult<T?> = when {
    bytes == null || bytes.isEmpty() -> SculkResult.success(null)

    bytes.size > Cookies.MAX_PAYLOAD ->
        SculkFailure.InvalidInput("cookie $asString", "at most ${Cookies.MAX_PAYLOAD} bytes", "${bytes.size} bytes")

    else -> codec.decode(asString, bytes)
}
