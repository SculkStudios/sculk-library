package studio.sculk.licensing

import studio.sculk.Secret
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale

internal sealed interface KeyParse {
    class Parsed(val normalised: Secret, val keyId: String?) : KeyParse {
        val fingerprint = KeyFormat.fingerprint(normalised.reveal())
    }

    enum class Rejected : KeyParse {
        EMPTY,
        TOO_LONG,
        NOT_PRINTABLE_ASCII,
        BAD_SHAPE,
        BAD_CHECK_GROUP,
    }
}

internal object KeyFormat {
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    private val shape = Regex("([$ALPHABET]{8})-([$ALPHABET]{26})([$ALPHABET]{2})")

    fun parse(raw: String): KeyParse {
        val trimmed = raw.trim { it == ' ' || it in '\t'..'\r' }
        if (trimmed.isEmpty()) return KeyParse.Rejected.EMPTY
        if (trimmed.length > 64) return KeyParse.Rejected.TOO_LONG
        if (trimmed.any { it !in ' '..'~' }) return KeyParse.Rejected.NOT_PRINTABLE_ASCII

        val upper = trimmed.uppercase(Locale.ROOT)
        if (!upper.startsWith("SLK-")) return KeyParse.Parsed(Secret(upper), null)

        val body = upper.drop(4).replace(" ", "").replace('O', '0').replace('I', '1').replace('L', '1')
        val (id, secret, check) = shape.matchEntire(body)?.destructured ?: return KeyParse.Rejected.BAD_SHAPE
        if (check != checkGroup(id, secret)) return KeyParse.Rejected.BAD_CHECK_GROUP
        return KeyParse.Parsed(Secret("SLK-$body"), id)
    }

    fun fingerprint(normalised: String): String = HexFormat.of().formatHex(hash(normalised), 0, 6)

    fun checkGroup(id: String, secret: String): String {
        val digest = hash("sculk-licensing/v1/keycheck\n$id-$secret")
        val bits = ((digest[0].toInt() and 255) shl 2) or ((digest[1].toInt() and 255) ushr 6)
        return "${ALPHABET[bits ushr 5]}${ALPHABET[bits and 31]}"
    }

    private fun hash(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray())
}
