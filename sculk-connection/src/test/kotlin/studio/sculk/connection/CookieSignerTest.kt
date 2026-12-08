package studio.sculk.connection

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.getOrThrow
import studio.sculk.time.SculkClock
import java.time.Instant
import kotlin.time.Duration.Companion.minutes

class CookieSignerTest {
    private class Clock(var now: Instant) : SculkClock {
        override fun now(): Instant = now

        override fun monotonicNanos(): Long = now.toEpochMilli() * 1_000_000
    }

    private val clock = Clock(Instant.parse("2026-12-08T12:00:00Z"))
    private val signer = CookieSigner.of(Secret("a".repeat(48)), clock).getOrThrow()
    private val token = CookieKey.of("lobby", "token", signer.signed(CookieCodec.utf8, 10.minutes))

    @Test
    fun `a signed value reads back as it was stored`() {
        val bytes = token.encodeChecked("rank=vip").getOrThrow()
        assertEquals(SculkResult.success("rank=vip"), token.decodeReceived(bytes))
    }

    @Test
    fun `an unsigned value from the client is refused`() {
        val refused = token.decodeReceived("rank=admin".toByteArray())
        assertInstanceOf(SculkFailure.InvalidInput::class.java, refused)
    }

    @Test
    fun `a value with one byte changed is refused`() {
        val bytes = token.encodeChecked("rank=vip").getOrThrow()
        bytes[bytes.size - 40] = (bytes[bytes.size - 40] + 1).toByte()
        val refused = token.decodeReceived(bytes) as SculkFailure.InvalidInput
        assertTrue("wrong signature" in refused.received, refused.describe())
    }

    @Test
    fun `a value signed for one key is refused under another`() {
        val other = CookieKey.of("lobby", "other", signer.signed(CookieCodec.utf8, 10.minutes))
        val bytes = token.encodeChecked("rank=vip").getOrThrow()
        assertInstanceOf(SculkFailure.InvalidInput::class.java, other.decodeReceived(bytes))
    }

    @Test
    fun `a value signed with another secret is refused`() {
        val stranger = CookieSigner.of(Secret("b".repeat(48)), clock).getOrThrow()
        val forged = CookieKey.of("lobby", "token", stranger.signed(CookieCodec.utf8, 10.minutes)).encodeChecked("rank=admin").getOrThrow()
        assertInstanceOf(SculkFailure.InvalidInput::class.java, token.decodeReceived(forged))
    }

    @Test
    fun `an expired value is refused`() {
        val bytes = token.encodeChecked("rank=vip").getOrThrow()
        clock.now = clock.now.plusSeconds(601)
        val refused = token.decodeReceived(bytes) as SculkFailure.InvalidInput
        assertTrue("expired" in refused.received, refused.describe())
    }

    @Test
    fun `a short secret is refused`() {
        assertInstanceOf(SculkFailure.InvalidInput::class.java, CookieSigner.of(Secret("short")))
    }

    @Test
    fun `the signer never prints its secret`() {
        assertEquals("CookieSigner(${Secret.REDACTED})", signer.toString())
    }

    @Test
    fun `a value above five kibibytes is refused before it is sent`() {
        val plain = CookieKey.of("lobby", "big", CookieCodec.bytes)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, plain.encodeChecked(ByteArray(Cookies.MAX_PAYLOAD + 1)))
        assertEquals(Cookies.MAX_PAYLOAD, plain.encodeChecked(ByteArray(Cookies.MAX_PAYLOAD)).getOrThrow().size)
    }

    @Test
    fun `no cookie reads as null`() {
        assertEquals(SculkResult.success(null), token.decodeReceived(null))
        assertEquals(SculkResult.success(null), token.decodeReceived(ByteArray(0)))
    }

    @Test
    fun `malformed UTF-8 from the client is refused`() {
        val plain = CookieKey.of("lobby", "name", CookieCodec.utf8)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, plain.decodeReceived(byteArrayOf(0xC3.toByte(), 0x28)))
    }

    @Test
    fun `a key outside resource location rules throws`() {
        assertThrows<IllegalArgumentException> { CookieKey.of("Lobby", "token", CookieCodec.utf8) }
        assertThrows<IllegalArgumentException> { CookieKey.of("lobby", "to ken", CookieCodec.utf8) }
    }

    @Test
    fun `a plugin name becomes a valid namespace`() {
        assertEquals("my_plugin-2", CookieKey.namespaceOf("My Plugin-2"))
        CookieKey.of(CookieKey.namespaceOf("Sculk Lobby!"), "token", CookieCodec.utf8)
    }
}
