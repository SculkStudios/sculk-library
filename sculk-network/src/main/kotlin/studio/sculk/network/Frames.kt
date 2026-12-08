package studio.sculk.network

import studio.sculk.Secret
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.Signature
import java.security.SignatureException
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal enum class FrameKind(val code: Byte) {
    MESSAGE(0),
    REQUEST(1),
    RESPONSE(2),
    FAILURE(3),

    /** A request whose payload starts with an idempotency key: a length byte and that many UTF-8 bytes. */
    IDEMPOTENT_REQUEST(4),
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
 * length (4), payload, then HMAC-SHA256 (32) over every byte before it. Version 2, used with a
 * [NodeIdentity], is the same followed by the sender's Ed25519 signature (64) over every byte before
 * it; [self] is this node's name, whose frames never arrive signed by a peer.
 */
internal class FrameCodec(secret: Secret, private val identity: NodeIdentity? = null, private val self: String? = null) {
    private val version: Byte = if (identity == null) VERSION else VERSION_SIGNED
    private val tail: Int = if (identity == null) 0 else SIGNATURE_SIZE

    // Signature instances are not thread-safe either.
    private val signers = identity?.let { owned ->
        ThreadLocal.withInitial { Signature.getInstance(NodeIdentity.ALGORITHM).apply { initSign(owned.signingKey) } }
    }

    // A key of its own, so the shared secret signs nothing else in this format even if an operator reused it elsewhere.
    private val key: SecretKeySpec = SecretKeySpec(hmac(SecretKeySpec(secret.reveal().toByteArray(), ALGORITHM), DOMAIN), ALGORITHM)

    // Mac instances are not thread-safe; frames are signed and checked on many threads at once.
    private val macs = ThreadLocal.withInitial { Mac.getInstance(ALGORITHM).apply { init(key) } }

    fun encode(frame: Frame): ByteArray {
        val strings = listOf(frame.from, frame.to, frame.type).map { it.toByteArray(Charsets.US_ASCII) }
        val signed = FIXED_HEADER + strings.sumOf { 1 + it.size } + 4 + frame.payload.size + MAC_SIZE
        val size = signed + tail
        val buffer = ByteBuffer.allocate(size)
        buffer.put(MAGIC_0).put(MAGIC_1).put(version).put(frame.kind.code)
        buffer.putLong(frame.id).putLong(frame.correlation).putLong(frame.sentAtMillis).putInt(frame.timeoutMillis)
        strings.forEach { buffer.put(it.size.toByte()).put(it) }
        buffer.putInt(frame.payload.size).put(frame.payload)
        val mac = macs.get()
        mac.update(buffer.array(), 0, signed - MAC_SIZE)
        buffer.put(mac.doFinal())
        signers?.get()?.let { signer ->
            signer.update(buffer.array(), 0, signed)
            buffer.put(signer.sign())
        }
        return buffer.array()
    }

    /** Checks [bytes] before reading any field it would act on: size, magic, version, then the signature. */
    fun decode(bytes: ByteArray, limit: Int): Decoded {
        if (bytes.size > limit) return Decoded.Oversized
        if (bytes.size < MIN_SIZE + tail || bytes[0] != MAGIC_0 || bytes[1] != MAGIC_1 || bytes[2] != version) {
            return Decoded.Unauthenticated
        }
        val signed = bytes.size - tail
        val mac = macs.get()
        mac.update(bytes, 0, signed - MAC_SIZE)
        val expected = mac.doFinal()
        if (!MessageDigest.isEqual(expected, bytes.copyOfRange(signed - MAC_SIZE, signed))) return Decoded.Unauthenticated
        val decoded = try {
            val buffer = ByteBuffer.wrap(bytes, 3, signed - 3 - MAC_SIZE)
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
        if (identity == null || decoded !is Decoded.Accepted) return decoded
        return if (signedBySender(decoded.frame, identity, bytes, signed)) decoded else Decoded.Unauthenticated
    }

    private fun signedBySender(frame: Frame, identity: NodeIdentity, bytes: ByteArray, signed: Int): Boolean {
        // Only this node's own broadcast comes back to it, and the network drops that unread.
        if (frame.from == self) return frame.to == Network.BROADCAST
        val key = identity.peerKeys[frame.from] ?: return false
        return try {
            Signature.getInstance(NodeIdentity.ALGORITHM).run {
                initVerify(key)
                update(bytes, 0, signed)
                verify(bytes, signed, SIGNATURE_SIZE)
            }
        } catch (_: SignatureException) {
            false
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
        const val VERSION_SIGNED: Byte = 2
        const val MAC_SIZE = 32
        const val SIGNATURE_SIZE = 64
        private const val FIXED_HEADER = 32
        private const val MIN_SIZE = FIXED_HEADER + 3 + 4 + MAC_SIZE

        /** The bytes a frame adds around its payload at most, with names and type of 64 characters each. */
        const val OVERHEAD: Int = FIXED_HEADER + 3 * 65 + 4 + MAC_SIZE + SIGNATURE_SIZE

        private fun hmac(key: SecretKeySpec, data: ByteArray): ByteArray = Mac.getInstance(ALGORITHM).apply { init(key) }.doFinal(data)

        /**
         * The recipient a frame names, read without checking its signature, for a relay that forwards
         * frames it cannot judge; the recipient checks them. Null when [bytes] is not a frame.
         */
        fun peekRecipient(bytes: ByteArray): String? = peekName(bytes, skip = 1)

        /** The sender a frame claims to be, read as [peekRecipient] reads the recipient. */
        fun peekSender(bytes: ByteArray): String? = peekName(bytes, skip = 0)

        private fun peekName(bytes: ByteArray, skip: Int): String? {
            val known = bytes.size >= MIN_SIZE && (bytes[2] == VERSION || bytes[2] == VERSION_SIGNED)
            if (!known || bytes[0] != MAGIC_0 || bytes[1] != MAGIC_1) return null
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
