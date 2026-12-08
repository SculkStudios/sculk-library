package studio.sculk.cache.valkey

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer

/** Cache events from the channel, which anyone with Valkey access can publish to. */
class CacheEventTest {
    private fun event(nameLength: Int, name: ByteArray, keyLength: Int, rest: ByteArray): ByteArray =
        ByteBuffer.allocate(16 + 2 + name.size + 4 + rest.size)
            .put(ByteArray(16)).put(1).put(nameLength.toByte()).put(name).putInt(keyLength).put(rest)
            .array()

    @Test
    fun `a well-formed event decodes to its cache, key and payload`() {
        val decoded = checkNotNull(CacheEvent.decode(event(5, "users".toByteArray(), 2, byteArrayOf(7, 8, 9))))
        assertEquals("users", decoded.cache)
        assertArrayEquals(byteArrayOf(7, 8), decoded.key)
        assertArrayEquals(byteArrayOf(9), decoded.payload)
    }

    @Test
    fun `a key length beyond the message is refused before anything is allocated`() {
        assertNull(CacheEvent.decode(event(5, "users".toByteArray(), Int.MAX_VALUE, byteArrayOf(1))))
        assertNull(CacheEvent.decode(event(5, "users".toByteArray(), -1, byteArrayOf(1))))
    }

    @Test
    fun `a name length beyond the message or a truncated message is refused`() {
        assertNull(CacheEvent.decode(event(200, "users".toByteArray(), 0, ByteArray(0))))
        assertNull(CacheEvent.decode(ByteArray(10)))
        assertNull(CacheEvent.decode(ByteArray(16 + 2)))
    }
}
