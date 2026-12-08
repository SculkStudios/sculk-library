package studio.sculk.network

import studio.sculk.Secret
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal enum class FrameKind(val code: Byte) {
    MESSAGE(0),
    REQUEST(1),
    RESPONSE(2),
    FAILURE(3),
    ;

    companion object {
        fun of(code: Byte): FrameKind? = entries.firstOrNull { it.code == code }
    }
}

/** One frame. [id] is unique per sender for replay detection; [correlation] pairs a response with its request. */
internal class Frame(
    val kind: FrameKind,
    val id: Long,
    val correlation: Long,
    val sentAtMillis: Long,
    val timeoutMillis: Int,
    val from: String,
    val to: String,
    val type: String,
    val payload: ByteArray,
)

internal sealed interface Decoded {
    class Accepted(val frame: Frame) : Decoded

    data object Oversized : Decoded

    data object Unauthenticated : Decoded

    data object Malformed : Decoded
}

/**
 * Frame layout, version 1, big-endian: magic `SK`, version, kind, id (8), correlation (8), sent-at
 * epoch millis (8), timeout millis (4), from, to and type (each a length byte and ASCII), payload
 * length (4), payload, then HMAC-SHA256 (32) over every byte before it.
 */
internal class FrameCodec(secret: Secret) {
    // A key of its own, so the shared secret (often Velocity's forwarding secret) signs nothing else in this format.
    private val key: SecretKeySpec = SecretKeySpec(hmac(SecretKeySpec(secret.reveal().toByteArray(), ALGORITHM), DOMAIN), ALGORITHM)

    // Mac instances are not thread-safe; frames are signed and checked on many threads at once.
    private val macs = ThreadLocal.withInitial { Mac.getInstance(ALGORITHM).apply { init(key) } }

    fun encode(frame: Frame): ByteArray {
        val strings = listOf(frame.from, frame.to, frame.type).map { it.toByteArray(Charsets.US_ASCII) }
        val size = FIXED_HEADER + strings.sumOf { 1 + it.size } + 4 + frame.payload.size + MAC_SIZE
        val buffer = ByteBuffer.allocate(size)
        buffer.put(MAGIC_0).put(MAGIC_1).put(VERSION).put(frame.kind.code)
        buffer.putLong(frame.id).putLong(frame.correlation).putLong(frame.sentAtMillis).putInt(frame.timeoutMillis)
        strings.forEach { buffer.put(it.size.toByte()).put(it) }
        buffer.putInt(frame.payload.size).put(frame.payload)
        val mac = macs.get()
        mac.update(buffer.array(), 0, size - MAC_SIZE)
        buffer.put(mac.doFinal())
        return buffer.array()
    }

    /** Checks [bytes] before reading any field it would act on: size, magic, version, then the signature. */
    fun decode(bytes: ByteArray, limit: Int): Decoded {
        if (bytes.size > limit) return Decoded.Oversized
        if (bytes.size < MIN_SIZE || bytes[0] != MAGIC_0 || bytes[1] != MAGIC_1 || bytes[2] != VERSION) return Decoded.Unauthenticated
        val mac = macs.get()
        mac.update(bytes, 0, bytes.size - MAC_SIZE)
        val expected = mac.doFinal()
        if (!MessageDigest.isEqual(expected, bytes.copyOfRange(bytes.size - MAC_SIZE, bytes.size))) return Decoded.Unauthenticated
        return try {
            val buffer = ByteBuffer.wrap(bytes, 3, bytes.size - 3 - MAC_SIZE)
            val kind = FrameKind.of(buffer.get()) ?: return Decoded.Malformed
            val id = buffer.long
            val correlation = buffer.long
            val sentAt = buffer.long
            val timeout = buffer.int
            val from = buffer.string()
            val to = buffer.string()
            val type = buffer.string()
            val length = buffer.int
            if (length < 0 || length != buffer.remaining()) return Decoded.Malformed
            val payload = ByteArray(length).also(buffer::get)
            Decoded.Accepted(Frame(kind, id, correlation, sentAt, timeout, from, to, type, payload))
        } catch (_: BufferUnderflowException) {
            Decoded.Malformed
        }
    }

    private fun ByteBuffer.string(): String {
        val length = get().toInt() and 0xFF
        val bytes = ByteArray(length).also(::get)
        return String(bytes, Charsets.US_ASCII)
    }

    companion object {
        private const val ALGORITHM = "HmacSHA256"
        private val DOMAIN = "sculk-network/1".toByteArray()
        private const val MAGIC_0 = 'S'.code.toByte()
        private const val MAGIC_1 = 'K'.code.toByte()
        const val VERSION: Byte = 1
        const val MAC_SIZE = 32
        private const val FIXED_HEADER = 32
        private const val MIN_SIZE = FIXED_HEADER + 3 + 4 + MAC_SIZE

        /** The bytes a frame adds around its payload at most, with names and type of 64 characters each. */
        const val OVERHEAD: Int = FIXED_HEADER + 3 * 65 + 4 + MAC_SIZE

        private fun hmac(key: SecretKeySpec, data: ByteArray): ByteArray = Mac.getInstance(ALGORITHM).apply { init(key) }.doFinal(data)

        /**
         * The recipient a frame names, read without checking its signature, for a relay that forwards
         * frames it cannot judge; the recipient checks them. Null when [bytes] is not a frame.
         */
        fun peekRecipient(bytes: ByteArray): String? = peekName(bytes, skip = 1)

        /** The sender a frame claims to be, read as [peekRecipient] reads the recipient. */
        fun peekSender(bytes: ByteArray): String? = peekName(bytes, skip = 0)

        private fun peekName(bytes: ByteArray, skip: Int): String? {
            if (bytes.size < MIN_SIZE || bytes[0] != MAGIC_0 || bytes[1] != MAGIC_1 || bytes[2] != VERSION) return null
            return try {
                val buffer = ByteBuffer.wrap(bytes, FIXED_HEADER, bytes.size - FIXED_HEADER)
                repeat(skip) {
                    val length = buffer.get().toInt() and 0xFF
                    buffer.position(buffer.position() + length)
                }
                val length = buffer.get().toInt() and 0xFF
                String(ByteArray(length).also(buffer::get), Charsets.US_ASCII)
            } catch (_: BufferUnderflowException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }
}
