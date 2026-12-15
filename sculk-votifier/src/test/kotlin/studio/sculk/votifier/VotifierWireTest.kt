package studio.sculk.votifier

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.Secret
import studio.sculk.getOrThrow
import studio.sculk.votifier.VoteRejection.Reason
import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class VotifierWireTest {
    private val token = Secret("token")
    private val tokens = VotifierTokens.of(mapOf("TopG" to token)).getOrThrow()

    private fun message(payload: String, signature: String = sign(payload)): ByteArray =
        VotifierJson.write("payload" to payload, "signature" to signature).toByteArray(StandardCharsets.UTF_8)

    private fun sign(payload: String, key: String = token.reveal()): String = Base64.getEncoder().encodeToString(
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
            doFinal(payload.toByteArray(StandardCharsets.UTF_8))
        },
    )

    private fun refusal(bytes: ByteArray, challenge: String = "abc"): Reason =
        assertInstanceOf(VotifierWire.Decoded.Refused::class.java, VotifierWire.decodeV2(bytes, challenge, tokens)).reason

    @Test
    fun `a payload as NuVotifier's own client writes it is accepted with a numeric timestamp kept as digits`() {
        val payload = """{"username":"Steve","address":"1.2.3.4","timestamp":1765713600123,"serviceName":"TopG","challenge":"abc"}"""

        val vote = assertInstanceOf(VotifierWire.Decoded.Accepted::class.java, VotifierWire.decodeV2(message(payload), "abc", tokens))

        assertEquals("Steve", vote.username)
        assertEquals("1.2.3.4", vote.address)
        assertEquals("1765713600123", vote.timestamp)
    }

    @Test
    fun `the signature covers the payload text exactly as sent`() {
        val payload = """{"serviceName":"TopG","username":"Steve","address":"","timestamp":"1","challenge":"abc"}"""
        val reformatted = payload.replace(",", ", ")

        assertEquals(Reason.BAD_SIGNATURE, refusal(message(reformatted, sign(payload))))
    }

    @Test
    fun `a signature that is not base64 is a bad signature`() {
        val payload = """{"serviceName":"TopG","username":"Steve","challenge":"abc"}"""

        assertEquals(Reason.BAD_SIGNATURE, refusal(message(payload, "%%%")))
    }

    @Test
    fun `a username longer than a Minecraft name is malformed`() {
        val payload = """{"serviceName":"TopG","username":"ThisNameIsFarTooLong","challenge":"abc"}"""

        assertEquals(Reason.MALFORMED, refusal(message(payload)))
    }

    @Test
    fun `an invalid uuid field is malformed`() {
        val payload = """{"serviceName":"TopG","username":"Steve","uuid":"nope","challenge":"abc"}"""

        assertEquals(Reason.MALFORMED, refusal(message(payload)))
    }

    @Test
    fun `invalid UTF-8 and a duplicate key are malformed`() {
        assertEquals(Reason.MALFORMED, refusal(byteArrayOf(0x7B, 0xC3.toByte(), 0x28, 0x7D)))
        assertEquals(Reason.MALFORMED, refusal("""{"payload":"{}","payload":"{}","signature":""}""".toByteArray()))
    }

    @Test
    fun `the JSON reader refuses deep nesting and accepts escapes`() {
        assertThrows<VotifierJson.Malformed> { VotifierJson.parseObject("{\"a\":" + "[".repeat(20) + "]".repeat(20) + "}") }
        assertEquals(mapOf("a" to "é\n\"x\""), VotifierJson.parseObject("""{"a":"\u00e9\n\"x\""}"""))
    }

    @Test
    fun `a v1 block round-trips through the key pair`() {
        val keys = VotifierKeys.generate()
        val block = checkNotNull(VotifierWire.encodeV1(keys.publicKey, "List", "Steve", "1.2.3.4", "42"))

        val vote = assertInstanceOf(VotifierWire.Decoded.Accepted::class.java, VotifierWire.decodeV1(block, keys.privateKey))

        assertEquals(256, block.size)
        assertEquals(listOf("List", "Steve", "1.2.3.4", "42"), listOf(vote.service, vote.username, vote.address, vote.timestamp))
    }

    @Test
    fun `a v1 vote keeps v2's limits, since anyone with the public key can send one`() {
        val keys = VotifierKeys.generate()
        val votes = listOf("List" to "x".repeat(17), "List" to "Steve\u001b[2J", "List\u0007" to "Steve")
        votes.forEach { (service, username) ->
            val block = checkNotNull(VotifierWire.encodeV1(keys.publicKey, service, username, "1.2.3.4", "42"))
            val refused = assertInstanceOf(VotifierWire.Decoded.Refused::class.java, VotifierWire.decodeV1(block, keys.privateKey))
            assertEquals(Reason.MALFORMED, refused.reason)
        }
    }

    @Test
    fun `an error answer has NuVotifier's shape with the reason as cause and the given text`() {
        val error = String(VotifierWire.error(Reason.REFUSED, "Try again \"later\"."), StandardCharsets.UTF_8)

        assertEquals("{\"status\":\"error\",\"cause\":\"REFUSED\",\"error\":\"Try again \\\"later\\\".\"}\r\n", error)
    }
}
