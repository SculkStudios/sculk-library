package studio.sculk.cache.valkey

import java.nio.ByteBuffer

/** One message on the events channel: who sent it, what happened, to which cache and key. */
internal class CacheEvent(val sender: ByteArray, val kind: Byte, val cache: String, val key: ByteArray, val payload: ByteArray) {
    companion object {
        private const val SENDER_BYTES = 16
        private const val UNSIGNED_BYTE = 0xFF

        /**
         * [message] decoded, or null when it is malformed. Anyone who can publish to Valkey can send
         * one, so every length is checked against the bytes left before anything is allocated.
         */
        fun decode(message: ByteArray): CacheEvent? {
            val buffer = ByteBuffer.wrap(message)
            if (buffer.remaining() < SENDER_BYTES + 2) return null
            val sender = ByteArray(SENDER_BYTES).also(buffer::get)
            val kind = buffer.get()
            val nameLength = buffer.get().toInt() and UNSIGNED_BYTE
            if (nameLength > buffer.remaining()) return null
            val name = String(ByteArray(nameLength).also(buffer::get), Charsets.UTF_8)
            if (buffer.remaining() < Int.SIZE_BYTES) return null
            val keyLength = buffer.int
            if (keyLength < 0 || keyLength > buffer.remaining()) return null
            val key = ByteArray(keyLength).also(buffer::get)
            val payload = ByteArray(buffer.remaining()).also(buffer::get)
            return CacheEvent(sender, kind, name, key, payload)
        }
    }
}
