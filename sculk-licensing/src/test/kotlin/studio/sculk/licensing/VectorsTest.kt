package studio.sculk.licensing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.api.parallel.Resources
import java.nio.file.Path
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.EdECPrivateKeySpec
import java.security.spec.NamedParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.HexFormat
import java.util.Locale
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readLines
import kotlin.io.path.readText

private const val MANIFEST_HASH = "a27952bf1b0bd3812cc7881eaac709add3767e8312f39fbaa2810b66505d3aba"
private val directory = Path.of("src/test/resources/vectors")
private val manifest = directory.resolve("MANIFEST.sha256")

private fun Path.sha256() = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(readBytes()))

internal fun vector(name: String): JsonObject = Json.parseToJsonElement(directory.resolve(name).readText()).jsonObject

internal fun JsonObject.obj(key: String) = getValue(key).jsonObject

internal fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

internal fun JsonObject.hex(key: String): ByteArray = HexFormat.of().parseHex(text(key))

private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.long

private fun JsonObject.strings(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }

private fun JsonObject.body(key: String) = getValue(key).jsonPrimitive.contentOrNull?.encodeToByteArray()

internal fun JsonObject.verificationContext(): VerificationContext = with(obj("context")) {
    VerificationContext(
        obj("roots").mapValues { requireNotNull(Envelope.decode(it.value.jsonPrimitive.content)) },
        strings("revoked_kids").toSet(),
        text("required_env"),
        number("now"),
    )
}

internal fun JsonObject.binding() = Binding(text("install_id"), text("product"), text("key_fp"), getValue("major").jsonPrimitive.int)

internal fun sign(seed: ByteArray, message: ByteArray): ByteArray {
    val key = KeyFactory.getInstance("Ed25519").generatePrivate(EdECPrivateKeySpec(NamedParameterSpec.ED25519, seed))
    return Signature.getInstance("Ed25519").run {
        initSign(key)
        update(message)
        sign()
    }
}

@ResourceLock(Resources.LOCALE)
internal class VectorsTest {
    @Test
    fun `the manifest has the agreed digest and accounts for every file exactly once`() {
        assertEquals(MANIFEST_HASH, manifest.sha256())
        val listed = manifest.readLines().map { line ->
            val (hash, name) = line.split("  ")
            assertEquals(hash, directory.resolve(name).sha256(), name)
            name
        }
        assertEquals(directory.listDirectoryEntries().map { it.name }.sorted() - manifest.name, listed)
    }

    @TestFactory
    fun `every vector agrees with the client`(): List<DynamicTest> {
        val files = directory.listDirectoryEntries().filter { it != manifest }.sorted()
        return files.flatMap { file ->
            require(file.name.endsWith(".json"))
            val doc = vector(file.name)
            if (file.name == "codes.json") {
                listOf(DynamicTest.dynamicTest(file.name) { catalogue(doc, files) })
            } else {
                val cases = doc.getValue("cases").jsonArray
                require(cases.isNotEmpty()) { file.name }
                cases.map { element ->
                    val case = element.jsonObject
                    DynamicTest.dynamicTest("${file.name} — ${case.text("name")}") { runCase(case) }
                }
            }
        }
    }

    private fun catalogue(doc: JsonObject, files: List<Path>) {
        assertEquals(1L, doc.number("format"))
        val refusals = doc.getValue("refusals").jsonArray.map { it.jsonObject }
        val names = RefusalCode.entries.filterNot { it == RefusalCode.OTHER }.map { it.name.lowercase() }
        assertEquals(names.sorted(), refusals.map { it.text("code") }.sorted())
        val codes = doc.getValue("lk").jsonArray.map { it.jsonObject }
        assertEquals(codes.size, codes.map { it.text("lk") }.distinct().size)
        assertEquals(codes.filter { it.text("class") == "refusal" }.map { it.text("lk") }.sorted(), refusals.map { it.text("lk") }.sorted())
        val cases = files.filter { it.name.startsWith("refusal-") }.flatMap { vector(it.name).getValue("cases").jsonArray }
        for (entry in refusals) {
            val matching = cases.map { it.jsonObject }.filter { it.obj("expected")["code"] == entry["code"] }
            assertTrue(matching.isNotEmpty())
            for (case in matching) {
                assertEquals(entry["status"], case.obj("response")["status"])
                assertEquals(entry["lk"], case.obj("expected")["lk"])
            }
        }
    }

    private fun runCase(case: JsonObject) {
        when (case.text("kind")) {
            "rfc8032" -> rfc(case)

            "spki" -> {
                val raw = requireNotNull(Envelope.decode(case.text("raw")))
                assertTrue(raw.contentEquals(case.hex("raw_hex")))
                assertTrue(Ed25519.spki(raw).contentEquals(case.hex("spki_hex")))
            }

            "base64url" -> {
                val decoded = Envelope.decode(case.text("input"))
                assertEquals(case.obj("expected").getValue("valid").jsonPrimitive.boolean, decoded != null)
                if (decoded != null) {
                    assertTrue(decoded.contentEquals(case.obj("expected").hex("bytes_hex")))
                    assertTrue(Base64.getUrlEncoder().withoutPadding().encodeToString(decoded) == case.text("input"))
                }
            }

            "signature" -> {
                val valid = Ed25519.verify(case.hex("public_key"), case.hex("message"), case.hex("signature"))
                assertEquals(case.obj("expected").getValue("valid").jsonPrimitive.boolean, valid)
            }

            "response" -> response(case)

            "offline" -> offline(case)

            "key" -> key(case)

            "fingerprint" -> assertTrue(KeyFormat.fingerprint(case.text("input")) == case.obj("expected").text("key_fp"))

            else -> error("Unknown vector kind")
        }
    }

    private fun rfc(case: JsonObject) {
        val message = case.hex("message")
        val raw = case.hex("public_key")
        val spki = case.hex("public_key_spki")
        val signature = case.hex("signature")
        assertTrue(sign(case.hex("secret_key"), message).contentEquals(signature))
        assertTrue(Ed25519.spki(raw).contentEquals(spki))
        assertTrue(Ed25519.verify(raw, message, signature))
        val verifier = Signature.getInstance("Ed25519")
        verifier.initVerify(KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(spki)))
        verifier.update(message)
        assertEquals(case.obj("expected").getValue("valid").jsonPrimitive.boolean, verifier.verify(signature))
    }

    private fun response(case: JsonObject) {
        val request = case.obj("request")
        val response = case.obj("response")
        val status = response.getValue("status").jsonPrimitive.intOrNull
        val result = Envelope.verify(status, response.body("body"), case.verificationContext(), request.binding(), request.text("nonce"))
        val expected = case.obj("expected")
        when (result) {
            is Response.Unreachable -> {
                assertEquals("unreachable", expected.text("outcome"))
                assertEquals(expected.text("lk"), result.lk)
            }

            is Response.Untrusted -> {
                assertEquals("untrusted", expected.text("outcome"))
                assertEquals(expected.text("lk"), result.lk)
                assertEquals(expected.strings("revoked_kids"), result.revokedKids.sorted())
            }

            is Response.Verdict -> {
                when (val payload = result.answer.payload) {
                    is Payload.Lease -> {
                        assertEquals("accepted", expected.text("outcome"))
                        if ("notices" in expected) assertTrue(expected.strings("notices") == payload.notices)
                    }

                    is Payload.Refusal -> {
                        assertEquals("refused", expected.text("outcome"))
                        assertTrue(expected.text("code") == payload.wireCode)
                        assertTrue(expected.text("code") == payload.code.name.lowercase())
                        assertTrue(expected.text("lk") == payload.lk)
                        if ("msg" in expected) assertEquals(expected.text("msg"), payload.message)
                    }

                    Payload.Deactivated -> assertEquals("deactivated", expected.text("outcome"))
                }
                assertEquals(expected.strings("warnings"), result.warnings)
                assertEquals(expected.strings("revoked_kids"), result.answer.revokedKids.sorted())
            }
        }
    }

    private fun offline(case: JsonObject) {
        val state = case.getValue("state").takeUnless { it === JsonNull }?.jsonObject?.let {
            Receipt(it.number("lease_received"), it.number("lease_iat"), it.number("high_water"))
        }
        val expected = case.obj("expected")
        when (val decision = OfflineLease.decide(case.body("stored"), state, case.obj("binding").binding(), case.verificationContext())) {
            is OfflineLease.Denied -> {
                assertEquals("denied", expected.text("outcome"))
                assertEquals(expected.text("lk"), decision.lk)
            }

            is OfflineLease.Allowed -> {
                assertEquals("allowed", expected.text("outcome"))
                assertEquals(expected.number("valid_until"), decision.validUntil)
                assertEquals(expected.number("high_water"), decision.highWater)
            }
        }
    }

    private fun key(case: JsonObject) {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.of("tr"))
            val expected = case.obj("expected")
            when (val parsed = KeyFormat.parse(case.text("input"))) {
                is KeyParse.Parsed -> {
                    assertTrue(expected.getValue("ok").jsonPrimitive.boolean)
                    assertTrue(expected.text("normalised") == parsed.normalised.reveal())
                    assertTrue(expected.text("key_fp") == parsed.fingerprint)
                    assertTrue(expected["key_id"]?.jsonPrimitive?.content == parsed.keyId)
                    assertEquals(if (parsed.keyId == null) "legacy" else "slk", expected.text("class"))
                }

                is KeyParse.Rejected -> {
                    assertTrue(!expected.getValue("ok").jsonPrimitive.boolean)
                    assertEquals(expected.text("reason"), parsed.name.lowercase())
                }
            }
        } finally {
            Locale.setDefault(original)
        }
    }
}
