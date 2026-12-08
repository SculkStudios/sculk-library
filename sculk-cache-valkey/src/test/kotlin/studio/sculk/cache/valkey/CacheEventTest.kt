package studio.sculk.cache.valkey

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.Secret
import studio.sculk.getOrThrow
import java.nio.ByteBuffer

/** Cache events from the channel, which anyone with Valkey access can publish to. */
class CacheEventTest {
    private val signer = checkNotNull(CacheSigning.of(Secret("a-cache-secret-of-at-least-thirty-two-bytes")).getOrThrow().signer)
    private val other = checkNotNull(CacheSigning.of(Secret("another-cache-secret-of-thirty-two-bytes")).getOrThrow().signer)
    private val sample = CacheEvent(ByteArray(16) { it.toByte() }, 1, 1_700_000_000_000, "users", byteArrayOf(7, 8), byteArrayOf(9))

    private fun event(nameLength: Int, name: ByteArray, keyLength: Int, rest: ByteArray): ByteArray =
        ByteBuffer.allocate(16 + 1 + 8 + 1 + name.size + 4 + rest.size)
            .put(ByteArray(16)).put(1).putLong(0).put(nameLength.toByte()).put(name).putInt(keyLength).put(rest)
            .array()

    @Test
    fun `a well-formed event decodes to its cache, time, key and payload`() {
        val decoded = checkNotNull(CacheEvent.decode(sample.encode(null), null))
        assertEquals("users", decoded.cache)
        assertEquals(1_700_000_000_000, decoded.sentAt)
        assertArrayEquals(byteArrayOf(7, 8), decoded.key)
        assertArrayEquals(byteArrayOf(9), decoded.payload)
    }

    @Test
    fun `a signed event decodes only under the same secret`() {
        val signed = sample.encode(signer)
        assertEquals("users", CacheEvent.decode(signed, signer)?.cache)
        assertNull(CacheEvent.decode(signed, other))
        assertNull(CacheEvent.decode(sample.encode(null), signer))
    }

    @Test
    fun `a signed event with any byte changed is dropped before it is decoded`() {
        val signed = sample.encode(signer)
        for (index in signed.indices) {
            val tampered = signed.copyOf().also { it[index] = (it[index] + 1).toByte() }
            assertNull(CacheEvent.decode(tampered, signer), "byte $index changed")
        }
    }

    @Test
    fun `a key length beyond the message is refused before anything is allocated`() {
        assertNull(CacheEvent.decode(event(5, "users".toByteArray(), Int.MAX_VALUE, byteArrayOf(1)), null))
        assertNull(CacheEvent.decode(event(5, "users".toByteArray(), -1, byteArrayOf(1)), null))
    }

    @Test
    fun `a name length beyond the message or a truncated message is refused`() {
        assertNull(CacheEvent.decode(event(200, "users".toByteArray(), 0, ByteArray(0)), null))
        assertNull(CacheEvent.decode(ByteArray(10), null))
        assertNull(CacheEvent.decode(ByteArray(16 + 2), null))
        assertNull(CacheEvent.decode(ByteArray(10), signer))
    }

    @Test
    fun `signatures over parts cannot be shifted from one part to the next`() {
        val signature = signer.sign(byteArrayOf(1, 2), byteArrayOf(3))
        assertTrue(signer.verifies(signature, byteArrayOf(1, 2), byteArrayOf(3)))
        assertFalse(signer.verifies(signature, byteArrayOf(1), byteArrayOf(2, 3)))
    }

    @Test
    fun `a signing secret under 32 bytes is refused, and unsigned is an explicit choice`() {
        assertInstanceOf(SculkFailure.InvalidInput::class.java, CacheSigning.of(Secret("short-secret")))
        assertFalse(CacheSigning.unsafeUnsigned().isSigned)
        assertFalse("a-cache-secret" in CacheSigning.of(Secret("a-cache-secret-of-at-least-thirty-two-bytes")).getOrThrow().toString())
    }
}
