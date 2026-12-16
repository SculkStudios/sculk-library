package studio.sculk.votifier

import studio.sculk.Secret
import studio.sculk.votifier.VoteRejection.Reason
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Votifier's wire format, as NuVotifier speaks it. The server greets every connection with
 * `VOTIFIER 2 <challenge>\n`. A v2 client answers with the magic `0x733A`, an unsigned 16-bit length
 * and that many bytes of UTF-8 JSON, `{"payload": "<json>", "signature": "<base64>"}`, where the
 * signature is HMAC-SHA256 of the payload text under the service's token and the payload echoes the
 * challenge; the server answers `{"status":"ok"}` or an error object, each ended by `\r\n`. A v1
 * client sends one 256-byte RSA (PKCS#1 v1.5) block of `VOTE\nservice\nusername\naddress\ntimestamp\n`
 * and gets no answer.
 */
internal object VotifierWire {
    const val V2_MAGIC: Int = 0x733A
    const val V1_BLOCK_BYTES: Int = 256

    // NuVotifier refuses longer names; Minecraft names are at most 16 characters.
    private const val MAX_USERNAME = 16
    private const val MAX_FIELD = 256
    private const val CHALLENGE_BITS = 130
    private const val CHALLENGE_RADIX = 32
    private const val HMAC = "HmacSHA256"
    private const val RSA = "RSA/ECB/PKCS1Padding"
    private val RANDOM = SecureRandom()

    /** What one message turned out to be. */
    sealed interface Decoded {
        class Accepted(val service: String, val username: String, val address: String, val timestamp: String) : Decoded

        class Refused(val reason: Reason, val service: String?) : Decoded
    }

    fun newChallenge(): String = BigInteger(CHALLENGE_BITS, RANDOM).toString(CHALLENGE_RADIX)

    fun greeting(challenge: String): ByteArray = "VOTIFIER 2 $challenge\n".toByteArray(StandardCharsets.UTF_8)

    fun ok(): ByteArray = (VotifierJson.write("status" to "ok") + "\r\n").toByteArray(StandardCharsets.UTF_8)

    // NuVotifier's error shape. The cause names the reason and the text is the receiver's own or a handler's refusal: nothing the
    // client sent and no token is echoed back.
    fun error(reason: Reason, text: String = explain(reason)): ByteArray =
        (VotifierJson.write("status" to "error", "cause" to reason.name, "error" to text) + "\r\n").toByteArray(StandardCharsets.UTF_8)

    fun explain(reason: Reason): String = when (reason) {
        Reason.BAD_RSA_BLOCK -> "The vote could not be decrypted; check the public key the list holds."
        Reason.BAD_SIGNATURE -> "Signature is not valid (invalid token?)"
        Reason.UNKNOWN_SERVICE -> "No token is configured for this service."
        Reason.BAD_CHALLENGE -> "Challenge is not valid"
        Reason.PAYLOAD_TOO_LARGE -> "The message is too long."
        Reason.RATE_LIMITED -> "Too many connections from this address."
        Reason.TIMEOUT -> "The vote was not sent in time."
        Reason.MALFORMED -> "The message is not a valid vote."
        Reason.CONNECTION_CAP -> "Too many connections."
        Reason.BAD_PROXY_HEADER -> "The connection did not begin with the PROXY header expected of it."
        Reason.PROTOCOL_DISABLED -> "This protocol is switched off on this server."
        Reason.REFUSED -> "The server refused the vote."
        Reason.HANDLER_TIMEOUT -> "The server could not record the vote in time."
        Reason.HANDLER_FAILED -> "The server could not record the vote."
    }

    /**
     * Decodes a v2 message received after greeting with [challenge], checking it against [tokens];
     * [onFallback] hears a service name that had no token of its own.
     */
    fun decodeV2(bytes: ByteArray, challenge: String, tokens: VotifierTokens, onFallback: (String) -> Unit = {}): Decoded {
        val text = utf8(bytes) ?: return Decoded.Refused(Reason.MALFORMED, null)
        val message = parse(text) ?: return Decoded.Refused(Reason.MALFORMED, null)
        val payloadText = message["payload"] as? String ?: return Decoded.Refused(Reason.MALFORMED, null)
        val signatureText = message["signature"] as? String ?: return Decoded.Refused(Reason.MALFORMED, null)
        val payload = parse(payloadText) ?: return Decoded.Refused(Reason.MALFORMED, null)
        val service = payload["serviceName"] as? String ?: return Decoded.Refused(Reason.MALFORMED, null)
        val claimed = service.take(MAX_FIELD)
        if (payload["challenge"] as? String != challenge) return Decoded.Refused(Reason.BAD_CHALLENGE, claimed)
        val token = tokens.find(service, onFallback) ?: return Decoded.Refused(Reason.UNKNOWN_SERVICE, claimed)
        val signature = try {
            Base64.getDecoder().decode(signatureText)
        } catch (_: IllegalArgumentException) {
            return Decoded.Refused(Reason.BAD_SIGNATURE, claimed)
        }
        // MessageDigest.isEqual takes time independent of where the two differ.
        if (!MessageDigest.isEqual(signature, sign(payloadText, token))) return Decoded.Refused(Reason.BAD_SIGNATURE, claimed)
        val username = payload["username"] as? String ?: return Decoded.Refused(Reason.MALFORMED, claimed)
        if (!isText(username, MAX_USERNAME) || !isText(service, MAX_FIELD)) return Decoded.Refused(Reason.MALFORMED, claimed)
        val uuid = payload["uuid"]
        if (uuid != null && (uuid !is String || !isUuid(uuid))) return Decoded.Refused(Reason.MALFORMED, claimed)
        val address = when (val value = payload["address"]) {
            null -> ""
            is String -> value
            else -> return Decoded.Refused(Reason.MALFORMED, claimed)
        }
        val timestamp = when (val value = payload["timestamp"]) {
            null -> ""
            is String -> value
            is VotifierJson.Number -> value.text
            else -> return Decoded.Refused(Reason.MALFORMED, claimed)
        }
        if (address.length > MAX_FIELD || timestamp.length > MAX_FIELD) return Decoded.Refused(Reason.MALFORMED, claimed)
        return Decoded.Accepted(service, username, address, timestamp)
    }

    /** Decodes one v1 block with [key]. */
    fun decodeV1(block: ByteArray, key: RSAPrivateKey): Decoded {
        val plain = try {
            Cipher.getInstance(RSA).run {
                init(Cipher.DECRYPT_MODE, key)
                doFinal(block)
            }
        } catch (_: GeneralSecurityException) {
            return Decoded.Refused(Reason.BAD_RSA_BLOCK, null)
        }
        val fields = String(plain, StandardCharsets.UTF_8).split('\n').map { it.trim() }
        if (fields.size < V1_FIELDS || fields[0] != "VOTE") return Decoded.Refused(Reason.MALFORMED, null)
        val (_, service, username, address, timestamp) = fields
        // Anyone holding the public key can send a vote, so its fields get the limits v2's do.
        val valid =
            isText(username, MAX_USERNAME) && isText(service, MAX_FIELD) && address.length <= MAX_FIELD && timestamp.length <= MAX_FIELD
        return if (valid) Decoded.Accepted(service, username, address, timestamp) else Decoded.Refused(Reason.MALFORMED, null)
    }

    // A control character in a name would break a log line or a terminal that shows it.
    private fun isText(value: String, longest: Int): Boolean = value.length <= longest && value.none { it.isISOControl() }

    /** A v1 block carrying the vote, encrypted with [key], or null when the fields do not fit one block. */
    fun encodeV1(key: RSAPublicKey, service: String, username: String, address: String, timestamp: String): ByteArray? {
        val plain = "VOTE\n$service\n$username\n$address\n$timestamp\n".toByteArray(StandardCharsets.UTF_8)
        if (plain.size > V1_BLOCK_BYTES - PKCS1_OVERHEAD) return null
        return Cipher.getInstance(RSA).run {
            init(Cipher.ENCRYPT_MODE, key)
            doFinal(plain)
        }
    }

    /** A framed v2 message answering [challenge], signed with [token]. */
    fun encodeV2(challenge: String, token: Secret, service: String, username: String, address: String, timestamp: String): ByteArray {
        val stamp = if (timestamp.isNotEmpty() && timestamp.all { it in '0'..'9' }) timestamp else VotifierJson.quote(timestamp)
        val payload = "{\"serviceName\":${VotifierJson.quote(service)},\"username\":${VotifierJson.quote(username)}," +
            "\"address\":${VotifierJson.quote(address)},\"timestamp\":$stamp,\"challenge\":${VotifierJson.quote(challenge)}}"
        val signature = Base64.getEncoder().encodeToString(sign(payload, token))
        val message = VotifierJson.write("payload" to payload, "signature" to signature).toByteArray(StandardCharsets.UTF_8)
        require(message.size <= MAX_FRAME) { "A v2 message is at most $MAX_FRAME bytes, not ${message.size}." }
        return ByteBuffer.allocate(FRAME_HEADER + message.size).putShort(V2_MAGIC.toShort()).putShort(message.size.toShort()).put(message)
            .array()
    }

    private fun sign(payload: String, token: Secret): ByteArray = Mac.getInstance(HMAC).run {
        init(SecretKeySpec(token.reveal().toByteArray(StandardCharsets.UTF_8), HMAC))
        doFinal(payload.toByteArray(StandardCharsets.UTF_8))
    }

    private fun parse(text: String): Map<String, Any?>? = try {
        VotifierJson.parseObject(text)
    } catch (_: VotifierJson.Malformed) {
        null
    }

    private fun utf8(bytes: ByteArray): String? = try {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

    private fun isUuid(text: String): Boolean = try {
        UUID.fromString(text)
        true
    } catch (_: IllegalArgumentException) {
        false
    }

    private const val V1_FIELDS = 5
    private const val PKCS1_OVERHEAD = 11
    private const val FRAME_HEADER = 4
    private const val MAX_FRAME = 65_535
}
