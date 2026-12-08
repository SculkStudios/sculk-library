package studio.sculk

import studio.sculk.annotation.SculkStable
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The one strength rule for every secret Sculk signs or authenticates with: network frames, shared
 * cache events, web authentication and login cookies. A secret holds at least [MIN_BYTES] bytes in
 * its UTF-8 form, 256 bits, the size of the HMAC-SHA256 key it keys. A captured signed message can be
 * brute-forced offline against a short, human-chosen secret, and HMAC is not a password hash.
 *
 * Messages never contain the secret, only its length.
 */
@SculkStable
public object SecretPolicy {
    /** The shortest secret accepted, in bytes of its UTF-8 form. */
    public const val MIN_BYTES: Int = 32

    /** How to make a secret that passes; shown with every refusal. */
    public const val GENERATE_HINT: String =
        "Generate one with `openssl rand -hex 32` (64 characters) and keep it in configuration, never in source."

    /** [secret] when it is strong enough for [purpose], otherwise [SculkFailure.InvalidInput]. For a secret read from configuration. */
    public fun check(secret: Secret, purpose: String): SculkResult<Secret> {
        val bytes = secret.reveal().toByteArray(Charsets.UTF_8).size
        if (bytes >= MIN_BYTES) return SculkResult.success(secret)
        return SculkFailure.InvalidInput(purpose, "a secret of at least $MIN_BYTES bytes", "$bytes bytes", GENERATE_HINT)
    }

    /** [secret], or [IllegalArgumentException] naming [purpose] when it is too short. For settings constructors. */
    public fun require(secret: Secret, purpose: String): Secret {
        val bytes = secret.reveal().toByteArray(Charsets.UTF_8).size
        kotlin.require(bytes >= MIN_BYTES) { "The $purpose has $bytes bytes; it needs at least $MIN_BYTES. $GENERATE_HINT" }
        return secret
    }

    /**
     * An HMAC-SHA256 key of 32 bytes derived from [secret] for one [domain], so a secret an operator
     * reuses for two purposes never signs the same bytes for both. Does not check the strength.
     */
    public fun derive(secret: Secret, domain: String): ByteArray {
        val mac = Mac.getInstance(HMAC_SHA256)
        mac.init(SecretKeySpec(secret.reveal().toByteArray(Charsets.UTF_8), HMAC_SHA256))
        return mac.doFinal(domain.toByteArray(Charsets.UTF_8))
    }

    private const val HMAC_SHA256 = "HmacSHA256"
}
