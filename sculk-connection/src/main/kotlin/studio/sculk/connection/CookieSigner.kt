package studio.sculk.connection

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.time.SculkClock
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.time.Duration

/**
 * Signs cookie values with HMAC-SHA256 under a secret only the servers know, and refuses any value it
 * did not sign, that was changed, that was moved from another key, or that has expired.
 *
 * A signed cookie proves the server issued it; it is not encrypted, so the client can still read
 * it. It can still be replayed until it expires: keep lifetimes short for anything that grants
 * power, and put a nonce or a version in the value when a replay matters. Every server that reads a
 * cookie another one wrote must share the secret, as a proxy and its backends do.
 */
@SculkExperimental
public class CookieSigner private constructor(private val key: ByteArray, private val clock: SculkClock) {
    /**
     * [codec] wrapped in a signature that expires [lifetime] after the value is stored. Layout: a version
     * byte, the expiry in epoch seconds, the value's bytes and a 32-byte MAC over the key name and all
     * of those, so a value signed for one key is refused under another.
     */
    public fun <T : Any> signed(codec: CookieCodec<T>, lifetime: Duration): CookieCodec<T> {
        require(lifetime.isPositive()) { "A signed cookie needs a positive lifetime, but was $lifetime." }
        return Signed(codec, lifetime)
    }

    private inner class Signed<T : Any>(private val inner: CookieCodec<T>, private val lifetime: Duration) : CookieCodec<T> {
        override fun encode(key: String, value: T): ByteArray {
            val payload = inner.encode(key, value)
            val expires = clock.now().epochSecond + lifetime.inWholeSeconds.coerceAtLeast(1)
            val body = ByteBuffer.allocate(HEADER + payload.size).put(VERSION).putLong(expires).put(payload).array()
            return body + mac(key, body)
        }

        override fun decode(key: String, bytes: ByteArray): SculkResult<T> {
            val location = "cookie $key"
            if (bytes.size < HEADER + MAC_BYTES || bytes[0] != VERSION) {
                return SculkFailure.InvalidInput(location, "a value signed by this server", "${bytes.size} unsigned bytes")
            }
            val body = bytes.copyOfRange(0, bytes.size - MAC_BYTES)
            val presented = bytes.copyOfRange(bytes.size - MAC_BYTES, bytes.size)
            // Constant time, so the time a refusal takes says nothing about how much of a forged MAC was right.
            if (!MessageDigest.isEqual(presented, mac(key, body))) {
                return SculkFailure.InvalidInput(location, "a value signed by this server", "a value with a wrong signature")
            }
            val expires = ByteBuffer.wrap(body, 1, Long.SIZE_BYTES).long
            if (clock.now().epochSecond >= expires) {
                return SculkFailure.InvalidInput(location, "an unexpired value", "a value that expired at epoch second $expires")
            }
            return inner.decode(key, body.copyOfRange(HEADER, body.size))
        }
    }

    private fun mac(key: String, body: ByteArray): ByteArray {
        val mac = Mac.getInstance(ALGORITHM)
        mac.init(SecretKeySpec(this.key, ALGORITHM))
        mac.update(DOMAIN)
        mac.update(key.toByteArray(Charsets.UTF_8))
        mac.update(0.toByte())
        return mac.doFinal(body)
    }

    override fun toString(): String = "CookieSigner(${Secret.REDACTED})"

    @SculkExperimental
    public companion object {
        /** The shortest secret accepted, in bytes of its UTF-8 form: 256 bits, the size of the MAC. */
        public const val MIN_SECRET_BYTES: Int = 32

        private const val ALGORITHM = "HmacSHA256"
        private const val VERSION: Byte = 1
        private const val HEADER = 1 + Long.SIZE_BYTES
        private const val MAC_BYTES = 32
        private val DOMAIN = "sculk-cookie-v1".toByteArray(Charsets.US_ASCII)

        /**
         * A signer for [secret], or [SculkFailure.InvalidInput] when it is shorter than [MIN_SECRET_BYTES].
         * The secret usually comes from configuration; generate it once with a secure random source.
         */
        public fun of(secret: Secret, clock: SculkClock = SculkClock.SYSTEM): SculkResult<CookieSigner> {
            val bytes = secret.reveal().toByteArray(Charsets.UTF_8)
            if (bytes.size < MIN_SECRET_BYTES) {
                return SculkFailure.InvalidInput(
                    "cookie signing secret",
                    "at least $MIN_SECRET_BYTES bytes",
                    "${bytes.size} bytes",
                    hint = "Generate a long random secret, for example 48 random bytes as hex, and keep it in configuration.",
                )
            }
            return SculkResult.success(CookieSigner(bytes, clock))
        }
    }
}
