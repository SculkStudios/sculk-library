package studio.sculk.licensing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64
import kotlin.random.Random

internal class EnvelopeTest {
    private val valid = vector("lease-valid.json").getValue("cases").jsonArray.first().jsonObject
    private val request = valid.obj("request")
    private val body = valid.obj("response").text("body").encodeToByteArray()
    private val original: VerificationContext = valid.verificationContext()

    private fun verify(bytes: ByteArray?, context: VerificationContext = original): Response =
        Envelope.verify(200, bytes, context, request.binding(), request.text("nonce"))

    private fun untrusted(bytes: ByteArray?, lk: String? = null, context: VerificationContext = original) {
        val answer = verify(bytes, context)
        assertTrue(answer is Response.Untrusted)
        if (lk != null) assertEquals(lk, (answer as Response.Untrusted).lk)
    }

    @Test
    fun `truncations and arbitrary bytes can never issue a verdict`() {
        for (size in body.indices) untrusted(body.copyOf(size))
        val random = Random(0x5C01C)
        repeat(512) { untrusted(random.nextBytes(random.nextInt(0, 16385))) }
        untrusted(null, "LK-21")
        untrusted(body + byteArrayOf(0xC0.toByte(), 0x80.toByte()), "LK-21")
        untrusted(body + byteArrayOf(0), "LK-21")
    }

    @Test
    fun `the response limit counts the entire UTF-8 body`() {
        val encoded = outer.with("rev", JsonArray(listOf(JsonPrimitive("文")))).toString().encodeToByteArray()
        val full = encoded.copyOf(16384)
        full.fill(32, encoded.size)
        assertTrue(verify(full) is Response.Verdict)
        untrusted(full + 32.toByte(), "LK-30")
    }

    @Test
    fun `deep containers huge numbers and lone surrogate escapes are handled without a verdict`() {
        val deep = "[".repeat(7000) + "0" + "]".repeat(7000)
        val huge = "9".repeat(14000)
        for (value in listOf(deep, huge, "1e$huge", "-0", "\"\\ud800\"", "\"\\udfff\"")) {
            untrusted("""{"v":$value,"kc":"AA","rev":[],"payload":"AA","sig":"AA"}""".encodeToByteArray(), "LK-30")
        }
        for (invalid in listOf("01", "true,", "1.", "1e", "[1,]", "\"\\u１２３４\"", "\"\\x20\"", "\"\n\"")) {
            untrusted("""{"v":$invalid,"kc":"AA","rev":[],"payload":"AA","sig":"AA"}""".encodeToByteArray(), "LK-21")
        }
    }

    @Test
    fun `scalar canonicality is checked independently of the signing provider`() {
        val cases = vector("noncanonical-s.json").getValue("cases").jsonArray
        assertTrue(Ed25519.canonicalS(cases[0].jsonObject.hex("signature")))
        assertFalse(Ed25519.canonicalS(cases[1].jsonObject.hex("signature")))
    }

    @Test
    fun `an exception during a lookup leaves the response untrusted`() {
        val roots = object : Map<String, ByteArray> by original.roots {
            override fun get(key: String): ByteArray = throw IllegalStateException()
        }
        val context = VerificationContext(roots, emptySet(), original.requiredEnv, original.now)
        untrusted(body, "LK-30", context)
    }

    // Re-sign each changed document with the two RFC fixture keys so every inner field reaches its own reader.
    private val keys = vector("rfc8032-ed25519.json").getValue("cases").jsonArray
    private val root = keys[0].jsonObject
    private val online = keys[1].jsonObject
    private val context = VerificationContext(mapOf("test-root-1" to root.hex("public_key")), setOf("test-earlier"), "test", original.now)
    private val outer = Json.parseToJsonElement(body.decodeToString()).jsonObject
    private val payload = decoded(outer, "payload")
    private val cert = decoded(decoded(outer, "kc"), "c").with("pub", JsonPrimitive(encode(online.hex("public_key"))))
    private val statement = buildJsonObject {
        put("typ", "revocation")
        put("revoked_kid", "test-previous")
        put("at", original.now)
    }

    private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun decoded(obj: JsonObject, key: String): JsonObject =
        Json.parseToJsonElement(requireNotNull(Envelope.decode(obj.text(key))).decodeToString()).jsonObject

    private fun JsonObject.with(key: String, value: JsonElement) = JsonObject(this + (key to value))

    private fun signature(key: JsonObject, domain: String, content: String): String =
        encode(sign(key.hex("secret_key"), "sculk-licensing/v1/$domain\n$content".encodeToByteArray()))

    private fun wrapper(domain: String, content: String): JsonObject = buildJsonObject {
        put("c", encode(content.encodeToByteArray()))
        put("r", "test-root-1")
        put("s", signature(root, domain, content))
    }

    private val certificate = wrapper("keycert", cert.toString())
    private val revocation = wrapper("revocation", statement.toString())

    private fun answer(content: String = payload.toString(), kc: JsonObject = certificate, rev: JsonObject = revocation): ByteArray =
        buildJsonObject {
            put("v", 1)
            put("kc", encode(kc.toString().encodeToByteArray()))
            put("rev", JsonArray(listOf(JsonPrimitive(encode(rev.toString().encodeToByteArray())))))
            put("payload", encode(content.encodeToByteArray()))
            put("sig", signature(online, "response", content))
        }.toString().encodeToByteArray()

    private fun wrongTypes(obj: JsonObject): Sequence<JsonObject> = sequence {
        for ((key, value) in obj) {
            yield(obj.with(key, if (value is JsonObject) JsonPrimitive(false) else JsonObject(emptyMap())))
            if (value is JsonObject) {
                for (nested in wrongTypes(value)) yield(obj.with(key, nested))
            }
            if (value is JsonArray) yield(obj.with(key, JsonArray(listOf(JsonPrimitive(1)))))
        }
    }

    @Test
    fun `wrong types in each envelope certificate lease and refusal field are untrusted`() {
        assertTrue(verify(answer(), context) is Response.Verdict)
        for (changed in wrongTypes(outer)) untrusted(changed.toString().encodeToByteArray(), "LK-30")
        for (changed in wrongTypes(certificate)) untrusted(answer(kc = changed), "LK-31", context)
        for (changed in wrongTypes(cert)) untrusted(answer(kc = wrapper("keycert", changed.toString())), "LK-31", context)
        val refusal = vector("refusal-key-revoked.json").getValue("cases").jsonArray.first().jsonObject
        val refused = decoded(Json.parseToJsonElement(refusal.obj("response").text("body")).jsonObject, "payload")
        for (document in listOf(payload, refused)) {
            assertTrue(verify(answer(document.toString()), context) is Response.Verdict)
            for (changed in wrongTypes(document)) untrusted(answer(changed.toString()), "LK-30", context)
        }
    }

    @Test
    fun `malformed revocations are ignored and verified ones survive subsequent failures`() {
        val malformed = wrongTypes(revocation) + wrongTypes(statement).map { wrapper("revocation", it.toString()) }
        for (changed in malformed) {
            val verdict = verify(answer(rev = changed), context) as Response.Verdict
            assertEquals(context.revokedKids, verdict.answer.revokedKids)
        }
        val failed = verify(answer("[]"), context) as Response.Untrusted
        assertEquals(setOf("test-earlier", "test-previous"), failed.revokedKids)
        assertEquals(setOf("test-earlier"), context.revokedKids)
    }

    @Test
    fun `offline decisions keep verified revocations and reject unrepresentable receipt times`() {
        val iat = payload.text("iat").toLong()
        val binding = request.binding()
        val stored = answer()
        val verdict = OfflineLease.decide(stored, Receipt(context.now, iat, context.now), binding, context)
        assertTrue(verdict is OfflineLease.Allowed)
        assertEquals(setOf("test-earlier", "test-previous"), verdict.revokedKids)
        val overflow = Receipt(Long.MAX_VALUE, iat, context.now)
        val denied = OfflineLease.decide(stored, overflow, binding, context) as OfflineLease.Denied
        assertEquals("LK-08", denied.lk)
        assertEquals(verdict.revokedKids, denied.revokedKids)
    }

    @Test
    fun `strict JSON applies inside signed objects including unknown fields`() {
        fun extra(value: String) = payload.toString().dropLast(1) + ""","extra":$value}"""
        for (value in listOf("-0", "1e2", "0.0", """{"a":1,"\u0061":2}""")) {
            untrusted(answer(extra(value)), "LK-30", context)
        }
        val nested = "[".repeat(4000) + "true" + "]".repeat(4000)
        assertTrue(verify(answer(extra(nested)), context) is Response.Verdict)
        val huge = payload.toString().replace(payload.text("iat"), "9".repeat(4096))
        untrusted(answer(huge), "LK-30", context)
        val duplicate = cert.toString().dropLast(1) + ""","typ":"keycert"}"""
        untrusted(answer(kc = wrapper("keycert", duplicate)), "LK-31", context)
        val invalid = wrapper("revocation", statement.toString().replace(original.now.toString(), "1.0"))
        val verdict = verify(answer(rev = invalid), context) as Response.Verdict
        assertEquals(context.revokedKids, verdict.answer.revokedKids)
    }
}
