@file:OptIn(SculkExperimental::class)

package studio.sculk.connection

import com.code_intelligence.jazzer.junit.FuzzTest
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.fuzz.withinBudget
import studio.sculk.getOrThrow
import studio.sculk.time.SculkClock
import java.time.Instant
import kotlin.time.Duration.Companion.minutes

class SignedCookieFuzzTest {
    private val signer = CookieSigner.of(Secret("a-test-secret-that-is-at-least-thirty-two-bytes"), clock).getOrThrow()
    private val codec = signer.signed(CookieCodec.utf8, 10.minutes)
    private val genuine = codec.encode(KEY, "rank=member")

    @FuzzTest
    fun `cookies this server did not sign are refused`(input: ByteArray) {
        val decoded = withinBudget { codec.decode(KEY, input) }
        when (decoded) {
            is SculkResult.Success -> check(input.contentEquals(genuine)) { "Accepted a cookie this server never signed: ${decoded.value}" }
            is SculkFailure -> check(decoded is SculkFailure.InvalidInput) { "Refused with $decoded instead of invalid input." }
        }
        check(CookieCodec.utf8.decode(KEY, input).let { it is SculkResult.Success || it is SculkFailure.InvalidInput })
    }

    @FuzzTest
    fun `changed or moved signed cookies are refused`(input: ByteArray) {
        if (input.isEmpty()) return
        val tampered = genuine.copyOf()
        // The first byte picks the position, the rest are XORed in from there; an all-zero change leaves it genuine.
        val start = (input[0].toInt() and 0xFF) % tampered.size
        for (index in 1 until input.size) {
            val at = (start + index - 1) % tampered.size
            tampered[at] = (tampered[at].toInt() xor input[index].toInt()).toByte()
        }
        val decoded = codec.decode(KEY, tampered)
        check(decoded is SculkFailure.InvalidInput || tampered.contentEquals(genuine)) { "Accepted a changed cookie." }
        check(codec.decode("other:key", genuine) is SculkFailure.InvalidInput) { "Accepted a cookie under another key." }
    }

    private companion object {
        const val KEY = "sculk:rank"

        // Fixed, so a cookie signed when the test starts never expires while it runs.
        val clock = object : SculkClock {
            override fun now(): Instant = Instant.parse("2026-01-01T00:00:00Z")

            override fun monotonicNanos(): Long = 0
        }
    }
}
