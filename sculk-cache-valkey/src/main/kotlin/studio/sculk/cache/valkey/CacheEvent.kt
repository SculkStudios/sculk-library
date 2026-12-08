package studio.sculk.cache.valkey

import java.nio.ByteBuffer

/**
 * One message on the events channel: who sent it, what happened, when, to which cache and key.
 * Laid out as sender (16), kind (1), sent-at epoch millis (8), name length (1), name, key length (4),
 * key, payload, then the signature over every byte before it when the caches are signed.
 */
internal class CacheEvent(
    val sender: ByteArray,
    val kind: Byte,
    val sentAt: Long,
    val cache: String,
    val key: ByteArray,
    val payload: ByteArray,
) {
    fun encode(signer: CacheSigner?): ByteArray {
        val name = cache.toByteArray(Charsets.UTF_8)
        val body = ByteBuffer.allocate(HEADER_BYTES + name.size + Int.SIZE_BYTES + key.size + payload.size)
            .put(sender).put(kind).putLong(sentAt).put(name.size.toByte()).put(name)
            .putInt(key.size).put(key).put(payload)
            .array()
        return if (signer == null) body else body + signer.sign(body)
    }

    companion object {
        private const val SENDER_BYTES = 16
        private const val HEADER_BYTES = SENDER_BYTES + 1 + Long.SIZE_BYTES + 1
        private const val UNSIGNED_BYTE = 0xFF

        /**
         * [message] decoded, or null when it is malformed or, with a [signer], not signed by it. Anyone
         * who can publish to Valkey can send one, so the signature is checked before anything is decoded
         * and every length against the bytes left before anything is allocated.
         */
        fun decode(message: ByteArray, signer: CacheSigner?): CacheEvent? {
            var size = message.size
            if (signer != null) {
                if (size < CacheSigner.SIZE) return null
                size -= CacheSigner.SIZE
                val body = message.copyOfRange(0, size)
                if (!signer.verifies(message.copyOfRange(size, message.size), body)) return null
            }
            val buffer = ByteBuffer.wrap(message, 0, size)
            if (buffer.remaining() < HEADER_BYTES) return null
            val sender = ByteArray(SENDER_BYTES).also(buffer::get)
            val kind = buffer.get()
            val sentAt = buffer.long
            val nameLength = buffer.get().toInt() and UNSIGNED_BYTE
            if (nameLength > buffer.remaining()) return null
            val name = String(ByteArray(nameLength).also(buffer::get), Charsets.UTF_8)
            if (buffer.remaining() < Int.SIZE_BYTES) return null
            val keyLength = buffer.int
            if (keyLength < 0 || keyLength > buffer.remaining()) return null
            val key = ByteArray(keyLength).also(buffer::get)
            val payload = ByteArray(buffer.remaining()).also(buffer::get)
            return CacheEvent(sender, kind, sentAt, name, key, payload)
        }
    }
}
