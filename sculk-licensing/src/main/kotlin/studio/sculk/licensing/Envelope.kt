package studio.sculk.licensing

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.security.MessageDigest
import java.util.Base64

internal class VerificationContext(val roots: Map<String, ByteArray>, val revokedKids: Set<String>, val requiredEnv: String, val now: Long)

internal class Binding(val installId: String, val product: String, val keyFp: String, val major: Int)

internal class Claims(val kid: String, val nonce: String, val iat: Long, val installId: String, val product: String, val keyFp: String) {
    fun matches(binding: Binding): Boolean = installId == binding.installId && product == binding.product && keyFp == binding.keyFp
}

internal enum class RefusalCode {
    KEY_UNKNOWN,
    KEY_SUSPENDED,
    KEY_REVOKED,
    KEY_EXPIRED,
    PRODUCT_MISMATCH,
    VERSION_NOT_ENTITLED,
    ACTIVATION_LIMIT,
    ACTIVATION_RESTRICTED,
    BLOCKED,
    ACTIVATION_BLOCKED,
    INSTALL_DEACTIVATED,
    OTHER,
}

internal sealed interface Payload {
    class Lease(
        val licence: String,
        val majorMin: Long,
        val majorMax: Long?,
        val features: List<String>,
        val renewAfter: Long,
        val notAfter: Long,
        val notices: List<String>,
    ) : Payload {
        fun covers(major: Int): Boolean = major >= majorMin && (majorMax == null || major <= majorMax)

        fun withinCaps(iat: Long): Boolean = notAfter - iat <= 168 * 3600 && renewAfter - iat <= 24 * 3600
    }

    class Refusal(val wireCode: String, val lk: String, val message: String, val retry: Boolean) : Payload {
        val code = RefusalCode.entries.firstOrNull { it.name.lowercase() == wireCode } ?: RefusalCode.OTHER
    }

    data object Deactivated : Payload
}

internal sealed interface Opened {
    val revokedKids: Set<String>

    class Verified(val claims: Claims, val payload: Payload, val certificateExpiry: Long, override val revokedKids: Set<String>) : Opened
}

internal sealed interface Response {
    class Unreachable(val lk: String) : Response

    class Untrusted(val lk: String, override val revokedKids: Set<String>) :
        Response,
        Opened

    class Verdict(val answer: Opened.Verified, val warnings: List<String>) : Response
}

internal object Envelope {
    private const val MAX_BYTES = 16 * 1024
    private val fields = setOf("v", "kc", "rev", "payload", "sig")
    private val kidPattern = Regex("(prod|test)-[a-z0-9-]{1,48}")
    private val productPattern = Regex("[a-z0-9-]{2,32}")
    private val fingerprintPattern = Regex("[0-9a-f]{12}")
    private val licencePattern = Regex("lic_[0-9A-HJKMNP-TV-Z]{10}")
    private val lkPattern = Regex("LK-[0-9]{2}")

    fun verify(status: Int?, body: ByteArray?, context: VerificationContext, binding: Binding, nonce: String): Response {
        when (status) {
            200, 403, 404, 409 -> Unit
            null -> return Response.Unreachable("LK-20")
            429 -> return Response.Unreachable("LK-22")
            in 500..599 -> return Response.Unreachable("LK-23")
            400, 422 -> return Response.Unreachable("LK-24")
            else -> return Response.Unreachable("LK-21")
        }

        val opened = when (val result = open(body ?: byteArrayOf(), context)) {
            is Response.Untrusted -> return result
            is Opened.Verified -> result
        }
        val claims = opened.claims
        val matchesNonce = MessageDigest.isEqual(nonce.encodeToByteArray(), claims.nonce.encodeToByteArray())
        if (!matchesNonce || !claims.matches(binding)) return Response.Untrusted("LK-34", opened.revokedKids)

        val warnings = when {
            context.now !in (claims.iat - 43200)..(claims.iat + 43200) -> listOf("LK-37")
            context.now !in (claims.iat - 300)..(claims.iat + 300) -> listOf("LK-36")
            else -> emptyList()
        }
        val lease = opened.payload
        if (lease is Payload.Lease) {
            if (!lease.withinCaps(claims.iat)) return Response.Untrusted("LK-38", opened.revokedKids)
            if (!lease.covers(binding.major)) return Response.Untrusted("LK-07", opened.revokedKids)
        }
        return Response.Verdict(opened, warnings)
    }

    /** Shared by online checks and stored leases. Verified revocations survive any later failure. */
    fun open(body: ByteArray, context: VerificationContext): Opened {
        val revoked = context.revokedKids.toMutableSet()
        fun fail(lk: String) = Response.Untrusted(lk, revoked)
        if (body.size > MAX_BYTES) return fail("LK-30")
        try {
            val document = StrictJson.readObject(body) ?: return fail("LK-21")
            val outer = document.fields
            if (!outer.keys.containsAll(fields)) return fail("LK-21")
            if (!document.strict || outer.keys != fields || outer.integer("v") != 1L) return fail("LK-30")
            val wrapperBytes = decode(outer.string("kc")) ?: return fail("LK-30")
            val statements = outer.strings("rev")
            val bytes = decode(outer.string("payload")) ?: return fail("LK-30")
            val signature = decode(outer.string("sig")) ?: return fail("LK-30")

            for (statement in statements) {
                val wrapper = decode(statement) ?: continue
                revocation(wrapper, context)?.let(revoked::add)
            }
            val cert = certificate(wrapperBytes, context) ?: return fail("LK-31")
            if (cert.kid in revoked) return fail("LK-32")
            if (!Ed25519.verify(cert.key, signed("response", bytes), signature)) return fail("LK-33")

            val obj = strictObject(bytes) ?: return fail("LK-30")
            val type = obj.string("typ")
            if (type != "lease" && type != "refusal" && type != "deactivated") return fail("LK-35")
            val claims = Claims(
                obj.string("kid", 64),
                obj.string("req", 64),
                obj.integer("iat"),
                obj.string("install_id", 64),
                obj.string("product").also { require(productPattern.matches(it)) },
                obj.string("key_fp").also { require(fingerprintPattern.matches(it)) },
            )
            val payload = when (type) {
                "lease" -> lease(obj, claims.iat)
                "refusal" -> refusal(obj)
                else -> Payload.Deactivated
            }
            if (claims.kid != cert.kid || claims.iat !in cert.start..cert.end) return fail("LK-35")
            return Opened.Verified(claims, payload, cert.end, revoked)
        } catch (_: Exception) {
            return fail("LK-30")
        }
    }

    private fun lease(obj: JsonObject, iat: Long): Payload.Lease {
        val licence = obj.string("licence")
        require(licencePattern.matches(licence))
        val ent = obj["ent"] as? JsonObject ?: malformed()
        val min = ent.integer("major_min")
        val max = if (ent["major_max"] === JsonNull) null else ent.integer("major_max")
        require(max == null || max >= min)
        val lease = obj["lease"] as? JsonObject ?: malformed()
        val renew = lease.integer("renew_after")
        val end = lease.integer("not_after")
        require(renew in iat..end && end > iat)
        val notices = obj.strings("notices").take(3).map { it.displayText() }
        return Payload.Lease(licence, min, max, ent.strings("features", 16), renew, end, notices)
    }

    private fun refusal(obj: JsonObject): Payload.Refusal {
        val lk = obj.string("lk")
        require(lkPattern.matches(lk))
        val retry = (obj["retry"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull ?: malformed()
        return Payload.Refusal(obj.string("code", 64), lk, obj.string("msg").displayText(), retry)
    }

    // Display limits are for senders. Keep types strict, including notices beyond the three shown.
    private fun String.displayText(): String = take(200).dropLastWhile(Char::isHighSurrogate)

    private class Certificate(val kid: String, val key: ByteArray, val start: Long, val end: Long)

    private fun certificate(wrapper: ByteArray, context: VerificationContext): Certificate? = parseSigned {
        val obj = unwrap(wrapper, "keycert", context)
        require(obj.keys == setOf("typ", "env", "kid", "pub", "nbf", "exp"))
        val env = obj.string("env")
        val kid = obj.string("kid")
        require(obj.string("typ") == "keycert" && env == context.requiredEnv)
        require(kidPattern.matches(kid) && kid.startsWith("$env-"))
        val key = decode(obj.string("pub", 64)) ?: malformed()
        require(Ed25519.validPoint(key))
        Certificate(kid, key, obj.integer("nbf"), obj.integer("exp"))
    }

    private fun revocation(wrapper: ByteArray, context: VerificationContext): String? = parseSigned {
        val obj = unwrap(wrapper, "revocation", context)
        require(obj.keys == setOf("typ", "revoked_kid", "at") && obj.string("typ") == "revocation")
        obj.integer("at")
        obj.string("revoked_kid").also { require(kidPattern.matches(it)) }
    }

    private inline fun <T> parseSigned(parse: () -> T): T? = try {
        parse()
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun unwrap(wrapper: ByteArray, domain: String, context: VerificationContext): JsonObject {
        val obj = strictObject(wrapper) ?: malformed()
        require(obj.keys == setOf("c", "r", "s"))
        val root = context.roots[obj.string("r", 64)] ?: malformed()
        val bytes = decode(obj.string("c", 8192)) ?: malformed()
        val signature = decode(obj.string("s", 128)) ?: malformed()
        require(Ed25519.verify(root, signed(domain, bytes), signature))
        return strictObject(bytes) ?: malformed()
    }

    private fun signed(domain: String, bytes: ByteArray): ByteArray = "sculk-licensing/v1/$domain\n".encodeToByteArray() + bytes

    fun decode(text: String): ByteArray? {
        if (text.isEmpty() || '=' in text) return null
        val bytes = try {
            Base64.getUrlDecoder().decode(text)
        } catch (_: IllegalArgumentException) {
            return null
        }
        // The JDK accepts nonzero unused bits in the last character.
        return bytes.takeIf { Base64.getUrlEncoder().withoutPadding().encodeToString(it) == text }
    }

    private fun strictObject(bytes: ByteArray): JsonObject? = StrictJson.readObject(bytes)?.takeIf { it.strict }?.fields

    private fun JsonObject.integer(name: String): Long {
        val value = this[name] as? JsonPrimitive ?: malformed()
        require(!value.isString)
        val number = value.content.toLongOrNull() ?: malformed()
        require(number in 0..9_007_199_254_740_991L)
        return number
    }

    private fun JsonElement?.text(max: Int): String {
        require(this is JsonPrimitive && isString && content.length <= max)
        return content
    }

    private fun JsonObject.string(name: String, max: Int = Int.MAX_VALUE): String = this[name].text(max)

    private fun JsonObject.strings(name: String, count: Int = Int.MAX_VALUE, max: Int = Int.MAX_VALUE): List<String> {
        val array = this[name] as? JsonArray ?: malformed()
        require(array.size <= count)
        return array.map { it.text(max) }
    }

    private fun malformed(): Nothing = throw IllegalArgumentException()
}
