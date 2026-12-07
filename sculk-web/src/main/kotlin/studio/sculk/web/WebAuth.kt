package studio.sculk.web

import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * How a route checks its caller. A request that fails gets 401 with no detail, before its handler
 * runs; checks that need no body run before the body is read, so an unauthenticated caller cannot
 * make the server buffer an upload. Every comparison takes the same time whatever the input, and a
 * secret shorter than [MIN_SECRET_LENGTH] characters throws [IllegalArgumentException].
 */
@SculkExperimental
public sealed class WebAuth {
    internal abstract val needsBody: Boolean

    internal abstract fun allows(request: WebRequest): Boolean

    /** Extra headers on the 401 answer. */
    internal open val challenge: List<Pair<String, String>> get() = emptyList()

    private class Bearer(private val token: Secret) : WebAuth() {
        override val needsBody: Boolean get() = false
        override val challenge: List<Pair<String, String>> get() = listOf("WWW-Authenticate" to "Bearer")

        override fun allows(request: WebRequest): Boolean {
            val header = request.header("Authorization") ?: return false
            val space = header.indexOf(' ')
            if (space < 0 || !header.substring(0, space).equals("Bearer", ignoreCase = true)) return false
            return constantTimeEquals(header.substring(space + 1).trim(), token.reveal())
        }

        override fun toString(): String = "WebAuth.bearer"
    }

    private class SharedSecret(private val header: String, private val secret: Secret) : WebAuth() {
        override val needsBody: Boolean get() = false

        override fun allows(request: WebRequest): Boolean {
            val value = request.header(header) ?: return false
            return constantTimeEquals(value, secret.reveal())
        }

        override fun toString(): String = "WebAuth.sharedSecret($header)"
    }

    private class Signature(private val header: String, private val key: SecretKeySpec, private val prefix: String) : WebAuth() {
        override val needsBody: Boolean get() = true

        override fun allows(request: WebRequest): Boolean {
            val value = request.header(header)?.trim() ?: return false
            if (!value.startsWith(prefix)) return false
            val claimed = decodeHex(value.substring(prefix.length)) ?: return false
            val actual = Mac.getInstance(HMAC_SHA256).apply { init(key) }.doFinal(request.rawBody)
            return MessageDigest.isEqual(actual, claimed)
        }

        override fun toString(): String = "WebAuth.hmacSha256($header)"
    }

    @SculkExperimental
    public companion object {
        public const val MIN_SECRET_LENGTH: Int = 12
        private const val HMAC_SHA256 = "HmacSHA256"
        private const val HEX_RADIX = 16

        /** `Authorization: Bearer <token>`, the scheme case-insensitive. Fails with `WWW-Authenticate: Bearer`. */
        public fun bearer(token: Secret): WebAuth = Bearer(checked(token))

        /** Header [header] holding exactly [secret]. */
        public fun sharedSecret(header: String, secret: Secret): WebAuth {
            WebHeaders.requireValid(header, "")
            return SharedSecret(header, checked(secret))
        }

        /**
         * A webhook signed with HMAC-SHA256 over the raw body, as GitHub sends it: header [header]
         * holds [prefix] and the lower- or upper-case hex digest. The signature covers no time, so a
         * captured request can be replayed; make handlers idempotent, or reject old ids in the payload.
         */
        public fun hmacSha256(header: String, secret: Secret, prefix: String = "sha256="): WebAuth {
            WebHeaders.requireValid(header, prefix)
            return Signature(header, SecretKeySpec(checked(secret).reveal().toByteArray(Charsets.UTF_8), HMAC_SHA256), prefix)
        }

        /** The hex HMAC-SHA256 of [body] under [secret], what a sender puts after the prefix of [hmacSha256]. */
        public fun signHmacSha256(secret: Secret, body: ByteArray): String = ETag.hex(
            Mac.getInstance(HMAC_SHA256).apply {
                init(SecretKeySpec(secret.reveal().toByteArray(Charsets.UTF_8), HMAC_SHA256))
            }.doFinal(body),
        )

        /**
         * Whether [a] equals [b], in time that depends on neither: both are hashed to SHA-256 first, so
         * not even the length of the expected value leaks.
         */
        public fun constantTimeEquals(a: String, b: String): Boolean {
            val digest = MessageDigest.getInstance("SHA-256")
            val left = digest.digest(a.toByteArray(Charsets.UTF_8))
            val right = digest.digest(b.toByteArray(Charsets.UTF_8))
            return MessageDigest.isEqual(left, right)
        }

        private fun checked(secret: Secret): Secret {
            require(secret.reveal().length >= MIN_SECRET_LENGTH) { "A web secret has at least $MIN_SECRET_LENGTH characters." }
            return secret
        }

        private fun decodeHex(hex: String): ByteArray? {
            if (hex.isEmpty() || hex.length % 2 != 0) return null
            val out = ByteArray(hex.length / 2)
            for (i in out.indices) {
                val high = Character.digit(hex[2 * i], HEX_RADIX)
                val low = Character.digit(hex[2 * i + 1], HEX_RADIX)
                if (high < 0 || low < 0) return null
                out[i] = ((high shl 4) or low).toByte()
            }
            return out
        }
    }
}
