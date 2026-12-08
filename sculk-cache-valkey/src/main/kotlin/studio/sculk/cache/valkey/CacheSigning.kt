package studio.sculk.cache.valkey

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.SecretPolicy
import studio.sculk.annotation.SculkExperimental
import studio.sculk.map
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * How shared caches authenticate what crosses Valkey. Signed, every event on the channel and every
 * value stored under the cache's keys carries an HMAC-SHA256 under a key derived from a secret every
 * server sharing the caches holds, as network frames do; an event or a value without a valid
 * signature is dropped and reported, so a client that can only reach Valkey cannot write or
 * invalidate cached state on the servers. Unsigned, Valkey access is the trust boundary.
 *
 * Every server sharing the caches uses the same choice and secret: a signed server reads an
 * unsigned one's entries as missing.
 */
@SculkExperimental
public class CacheSigning private constructor(internal val signer: CacheSigner?) {
    /** Whether events and stored values are signed. */
    public val isSigned: Boolean get() = signer != null

    override fun toString(): String = if (isSigned) "CacheSigning(signed, ${Secret.REDACTED})" else "CacheSigning(unsigned)"

    @SculkExperimental
    public companion object {
        /**
         * Signing with [secret], or [SculkFailure.InvalidInput] when it fails [SecretPolicy] (under 32
         * bytes). Use a secret of its own, not the network secret.
         */
        public fun of(secret: Secret): SculkResult<CacheSigning> =
            SecretPolicy.check(secret, "cache signing secret").map { CacheSigning(CacheSigner(SecretPolicy.derive(it, DOMAIN))) }

        /**
         * No signatures. Anyone who can publish to Valkey or write the cache's keys can then change
         * what every server holds; choose it only when Valkey is reachable by nothing but trusted servers.
         */
        public fun unsafeUnsigned(): CacheSigning = UNSIGNED

        private const val DOMAIN = "sculk-cache/1"
        private val UNSIGNED = CacheSigning(null)
    }
}

/** HMAC-SHA256 over length-prefixed parts, so no two different part lists sign the same bytes. */
internal class CacheSigner(key: ByteArray) {
    private val spec = SecretKeySpec(key, ALGORITHM)

    // Mac instances are not thread-safe; events arrive on Lettuce threads while caches write on others.
    private val macs = ThreadLocal.withInitial { Mac.getInstance(ALGORITHM).apply { init(spec) } }

    fun sign(vararg parts: ByteArray): ByteArray {
        val mac = macs.get()
        mac.reset()
        val length = ByteBuffer.allocate(Int.SIZE_BYTES)
        for (part in parts) {
            mac.update(length.clear().putInt(part.size).array())
            mac.update(part)
        }
        return mac.doFinal()
    }

    fun verifies(signature: ByteArray, vararg parts: ByteArray): Boolean = MessageDigest.isEqual(sign(*parts), signature)

    companion object {
        const val SIZE: Int = 32
        private const val ALGORITHM = "HmacSHA256"
    }
}
