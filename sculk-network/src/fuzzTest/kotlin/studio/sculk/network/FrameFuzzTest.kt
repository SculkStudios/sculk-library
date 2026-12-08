package studio.sculk.network

import com.code_intelligence.jazzer.junit.FuzzTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import studio.sculk.Secret
import studio.sculk.fuzz.withinBudget
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class FrameFuzzTest {
    @FuzzTest
    fun `unsigned bytes are never accepted and never throw`(input: ByteArray) {
        withinBudget {
            val decoded = codec.decode(input, LIMIT)
            check(decoded !is Decoded.Accepted) { "Accepted a frame nobody signed." }
            FrameCodec.peekRecipient(input)
            FrameCodec.peekSender(input)
        }
    }

    @FuzzTest
    fun `signed bodies decode and encode back, or are malformed`(input: ByteArray) {
        val signed = sign(input)
        withinBudget {
            when (val decoded = codec.decode(signed, LIMIT)) {
                is Decoded.Accepted -> {
                    val frame = decoded.frame
                    // Names are ASCII; other bytes read as a replacement character, which cannot encode back to themselves.
                    val ascii = listOf(frame.from, frame.to, frame.type).all { name -> name.all { it.code < ASCII } }
                    check(!ascii || codec.encode(frame).contentEquals(signed)) { "An accepted frame does not encode back." }
                }

                Decoded.Malformed, Decoded.Oversized -> {}

                Decoded.Unauthenticated -> check(signed.size < SMALLEST_FRAME) { "A frame signed with the secret was refused as unsigned." }
            }
            FrameCodec.peekRecipient(signed)
            FrameCodec.peekSender(signed)
        }
    }

    @FuzzTest
    fun `peer payloads decode to their type or to nothing`(input: ByteArray) {
        withinBudget {
            NetworkNode.decode(Announcement.serializer(), input)
            NetworkNode.decode(ListSerializer(String.serializer()), input)
            NetworkNode.decode(MapSerializer(String.serializer(), Long.serializer()), input)
        }
    }

    @Serializable
    private data class Announcement(val server: String, val players: Int, val tags: List<String> = emptyList(), val motd: String? = null)

    private companion object {
        const val LIMIT = 64 * 1024
        const val ASCII = 0x80

        // Header, three empty names, payload length and MAC: anything shorter is refused before its MAC is read.
        const val SMALLEST_FRAME = 32 + 3 + 4 + FrameCodec.MAC_SIZE
        const val SECRET = "fuzzing-secret-of-at-least-thirty-two-bytes"
        val codec = FrameCodec(Secret(SECRET))

        // The codec's key, derived as it derives it: a domain-separated HMAC of the shared secret.
        val key = SecretKeySpec(
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(SECRET.toByteArray(), "HmacSHA256")) }
                .doFinal("sculk-network/1".toByteArray()),
            "HmacSHA256",
        )

        /** [body] after a version 1 header and before a valid MAC, so decoding reaches the fields. */
        fun sign(body: ByteArray): ByteArray {
            val unsigned = byteArrayOf('S'.code.toByte(), 'K'.code.toByte(), FrameCodec.VERSION) + body
            return unsigned + Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(unsigned)
        }
    }
}
