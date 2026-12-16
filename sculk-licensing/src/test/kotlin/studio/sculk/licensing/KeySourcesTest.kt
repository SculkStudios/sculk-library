package studio.sculk.licensing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.api.parallel.Resources
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeLicenseServer
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

internal class KeySourcesTest {
    @TempDir
    lateinit var folder: Path

    @Test
    fun `missing fallback and malformed keys touch neither disk nor network`() = client(folder.resolve("data")) {
        start(KeySources.embedded("fallback", fallbackTexts = setOf("fallback"))).expect(LicenseCode.LK_01)
        for (empty in listOf(" ", "%%__KEY__%%")) start(KeySources.embedded(empty)).expect(LicenseCode.LK_02)
        start(KeySources.firstOf(KeySources.environment("SCULK_ABSENT_EXAMPLE_8003"), KeySources.yaml(folder.resolve("missing.yml"))))
            .expect(LicenseCode.LK_03)
        start(KeySources.embedded(fixtureKey(8))).expect(LicenseCode.LK_04)
        assertTrue(provider.requests.isEmpty())
        assertFalse(this.folder.exists())
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    fun `sources resolve in order and remember other copies without rewriting YAML`() = client(folder) {
        val path = folder.resolve("config.yml")
        val config = "license:\n  key: \"${fixtureKey().lowercase()}\"\n"
        path.writeText(config)
        val file = folder.resolve("key.txt")
        file.writeText(fixtureKey(1))
        val property = "sculk.example.license.test"
        val old = System.setProperty(property, fixtureKey())
        try {
            val keys = KeySources.firstOf(KeySources.systemProperty(property), KeySources.file(file), KeySources.yaml(path))
            val license = start(keys).getOrThrow()
            assertEquals(LicenseSource.PROPERTY, license.origin)
            assertEquals(setOf(LicenseSource.YAML), license.alsoHeldBy)
            assertEquals("866fcd02d4fa", license.fingerprint)
            assertEquals(config, path.readText())
            path.writeText("license: [\n")
            val bad = KeySources.yaml(path).resolve() as LicenseFailure
            assertTrue(bad.hint.orEmpty().contains("config.yml"))
            val fallback = KeySources.firstOf(KeySources.yaml(path), KeySources.file(file))
            assertEquals(LicenseSource.FILE, fallback.resolve().getOrThrow().primary.origin)
        } finally {
            if (old == null) System.clearProperty(property) else System.setProperty(property, old)
        }
    }

    @Test
    fun `a verified download refusal gives way to a different configured key`() = client(folder) {
        val file = folder.resolve("key.txt")
        file.writeText(fixtureKey(1))
        val chain = KeySources.firstOf(sources, KeySources.file(file))
        val actual = SculkLicensingProvider(server)
        provider.sequence(
            LicenseProvider {
                server.refuse("key_revoked", "LK-12")
                actual.validate(it).also { server.accept() }
            },
        )
        val license = start(chain).getOrThrow()
        assertEquals(LicenseSource.FILE, license.origin)
        assertEquals("b4854ff5c1e8", license.fingerprint)
        assertEquals(2, provider.requests.size)
        license.close()
        server.failWith(503)
        start(chain).getOrThrow().also { assertEquals(LicenseSource.FILE, it.origin) }.close()
        server.refuse("key_suspended", "LK-11")
        start(chain).expect(LicenseCode.LK_11)
        assertEquals(6, provider.requests.size)
    }

    @Test
    fun `owner messages are local actionable and neutral`() {
        for (code in LicenseCode.entries) {
            val line = LicenseMessages.message(code)
            assertTrue(line.contains(code.lk) && line.length in 35..160 && '\n' !in line)
            val terms = Regex("(?i)signature|payload|nonce|ed25519|envelope|cryptography|keycert|tamper|fingerprint|revoked_kid")
            assertFalse(terms.containsMatchIn(line))
        }
    }

    @Test
    fun `diagnostics and local records never echo credentials or signed content`() = client(folder) {
        val key = fixtureKey()
        server.accept(notices = listOf(key, "Owner note"))
        val license = open()
        val request = provider.requests.single()
        val response = FakeLicenseServer(clock).post(request.endpoint, request.body())
        val signed = Json.parseToJsonElement(
            checkNotNull(Envelope.decode(lease.readText().substringAfter("envelope=").trim())).decodeToString(),
        ).jsonObject
        provider.sequence(LicenseProvider { throw IllegalArgumentException(key) })
        license.recheck()
        val facts = license.facts()
        val findings = LicenseDoctor.check("example").run(facts)
        assertTrue(findings.any { "Owner note" in it.message })
        val output = listOf(
            license, sources, request, request.key, response, facts, findings, log, install.readText(), state.readText(), lease.readText(),
        ).joinToString()
        for (secret in listOf(key, signed.text("payload"), signed.text("sig"))) assertFalse(output.contains(secret))
        assertTrue(runtime.logged.entries.all { it.cause == null })
    }

    @Test
    fun `wire fields use placeholders limits and fresh base64url ids`() = client(folder) {
        val source = KeySources.embedded(fixtureKey(), "a".repeat(50), listOf("%%__N__%%", "b".repeat(80), "", "ok", "extra"))
        val license = start(source).getOrThrow()
        license.recheck()
        license.deactivate()
        val requests = provider.requests
        assertEquals(3, requests.map { it.nonce }.toSet().size)
        assertEquals(1, requests.map { it.installId }.toSet().size)
        for (request in requests) {
            for (id in listOf(request.nonce, request.installId)) {
                assertEquals(22, id.length)
                assertEquals(16, Envelope.decode(id)?.size)
            }
        }
        val body = Json.parseToJsonElement(requests.first().body().decodeToString()).jsonObject
        assertEquals(setOf("v", "key", "product", "version", "install_id", "nonce", "ts", "client", "build"), body.keys)
        assertEquals(setOf("lib", "mc", "java", "os", "platform"), body.obj("client").keys)
        assertEquals("paper", body.obj("client").text("platform"))
        assertEquals(32, body.obj("build").text("user").length)
        val markers = body.obj("build").getValue("n").jsonArray
        assertEquals(4, markers.size)
        assertEquals("null", markers.first().toString())
        assertEquals(66, markers[1].toString().length)
        val release = Json.parseToJsonElement(requests.last().body().decodeToString()).jsonObject
        assertEquals(setOf("v", "key", "product", "install_id", "nonce"), release.keys)
    }
}
