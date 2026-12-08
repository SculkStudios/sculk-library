package studio.sculk

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CborBoundsTest {
    private fun cbor(vararg bytes: Int) = ByteArray(bytes.size) { bytes[it].toByte() }

    @Test
    fun `values whose declared lengths fit are accepted, nested, tagged or indefinite`() {
        assertTrue(CborBounds.fits(cbor(0x00)))
        assertTrue(CborBounds.fits(cbor(0x1B, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF)))
        assertTrue(CborBounds.fits(cbor(0x82, 0x61, 'a'.code, 0x80)))
        assertTrue(CborBounds.fits(cbor(0xA1, 0x61, 'k'.code, 0x9F, 0x01, 0x02, 0xFF)))
        assertTrue(CborBounds.fits(cbor(0xC1, 0x1A, 0x00, 0x00, 0x00, 0x01)))
        assertTrue(CborBounds.fits(cbor(0x7F, 0x61, 'a'.code, 0xFF)))
        assertTrue(CborBounds.fits(cbor(0xFB, 0, 0, 0, 0, 0, 0, 0, 0)))
    }

    // Regression: these five-byte headers made kotlinx-serialization allocate for 2^31 elements and throw OutOfMemoryError.
    @Test
    fun `an array, map, string or byte string declaring more than the bytes that follow is refused`() {
        assertFalse(CborBounds.fits(cbor(0x9A, 0x7F, 0xFF, 0xFF, 0xFF)))
        assertFalse(CborBounds.fits(cbor(0xBA, 0x7F, 0xFF, 0xFF, 0xFF)))
        assertFalse(CborBounds.fits(cbor(0x7A, 0x7F, 0xFF, 0xFF, 0xFF)))
        assertFalse(CborBounds.fits(cbor(0x5A, 0x7F, 0xFF, 0xFF, 0xFF)))
        assertFalse(CborBounds.fits(cbor(0x9B, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF)))
        assertFalse(CborBounds.fits(cbor(0xA2, 0x01, 0x02, 0x03)))
    }

    @Test
    fun `truncated, unterminated, malformed or too deeply nested input is refused`() {
        assertFalse(CborBounds.fits(ByteArray(0)))
        assertFalse(CborBounds.fits(cbor(0x19, 0x01)))
        assertFalse(CborBounds.fits(cbor(0x9F, 0x01)))
        assertFalse(CborBounds.fits(cbor(0xFF)))
        assertFalse(CborBounds.fits(cbor(0x1C)))
        assertFalse(CborBounds.fits(cbor(0xDF, 0x00)))
        assertFalse(CborBounds.fits(ByteArray(CborBounds.MAX_DEPTH + 1) { 0x81.toByte() } + 0x00))
        assertTrue(CborBounds.fits(ByteArray(CborBounds.MAX_DEPTH) { 0x81.toByte() } + 0x00))
    }
}
