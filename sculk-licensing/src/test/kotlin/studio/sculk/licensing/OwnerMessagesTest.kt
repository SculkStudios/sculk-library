@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package studio.sculk.licensing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.getOrThrow
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.net.http.HttpTimeoutException
import java.nio.file.Path
import java.security.cert.CertificateException
import java.util.concurrent.CompletionException
import javax.net.ssl.SSLHandshakeException
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

internal class OwnerMessagesTest {
    @TempDir
    lateinit var folder: Path

    @Test
    fun `only the verified case specific sentence is printed and it stays on one plain line`() = client(folder) {
        val text = "Free a place at https://portal.invalid."
        server.refuse("activation_limit", "LK-16", 409, text)
        val failure = start() as LicenseFailure
        assertEquals("[LK-16] $text", failure.describe())
        assertEquals(1, log.count { it.endsWith(failure.message) })
        assertFalse(log.any { "server or network limit" in it })
        val marked = "<red>Network</red>\u001b[31m is\nfull\u00a7c\u202e\u2066\u2028 today."
        server.refuse("activation_limit", "LK-16", 409, marked)
        start()
        assertTrue(log.any { "Network" in it && "today" in it })
        assertFalse(log.any { Regex("[<>\u001b\u00a7\u202e\u2066\u2028\\n]|\\[31m").containsMatchIn(it) })
        server.unsignedRefusal(403)
        start(via = LicenseProvider { LicenseResponse(403, "Private body".encodeToByteArray()) })
        assertFalse(log.any { "Private body" in it })
    }

    @Test
    fun `a long signed sentence is shortened without losing the refusal`() = client(folder) {
        val text = "Use the key from your account. ".repeat(7).take(200).trimEnd().padEnd(200, '.')
        server.refuse("activation_limit", "LK-16", 409, text)
        assertEquals("[LK-16] $text", (start() as LicenseFailure).message)
        val before = log.size
        server.refuse("key_suspended", "LK-11", message = "$text!")
        assertEquals("[LK-11] $text", (start() as LicenseFailure).message)
        assertTrue(log.drop(before).none { "$text!" in it })
        assertTrue(log.drop(before).any { "[LK-11] $text" in it })
    }

    @Test
    fun `a future refusal retains its own reference and guidance`() = client(folder) {
        server.refuse("new_reason", "LK-88", message = "Confirm the move in your account.")
        val result = start() as LicenseFailure
        assertEquals("[LK-88] Confirm the move in your account.", result.message)
        assertTrue(log.any { result.message in it })
    }

    @Test
    fun `support reference is searchable while private fields stay out`() = client(folder) {
        server.refuse("key_revoked", "LK-12")
        val id = "019bb123-abcd-7123-8123-000000000001"
        start(via = withRequestId(id))
        val short = provider.requests.single().installId.take(8)
        assertEquals(
            "[Example] Support | LK-12 | example 1.2.3 | key 866fcd02d4fa | jar | install $short | " +
                "request $id | 2026-01-01T00:00:00Z | cause http-403",
            log.last(),
        )
        start(via = withRequestId(fixtureKey()))
        assertFalse(log.any { fixtureKey() in it })
        assertTrue("request -" in log.last())
        assertFalse(log.last().contains(folder.toString()))
    }

    @Test
    fun `each download refusal tries the configured key once and stays in Doctor`() = client(folder) {
        val keys = configKeys()
        for (code in RefusalCode.entries - RefusalCode.INSTALL_DEACTIVATED) {
            val before = provider.requests.size
            rejectFirst(code.name.lowercase())
            val license = start(keys).getOrThrow()
            assertEquals(LicenseSource.YAML, license.origin)
            assertEquals(before + 2, provider.requests.size)
            assertTrue(log.last().contains("configuration"))
            license.recheck().getOrThrow()
            assertTrue(license.facts().findings.any { it.kind == "download-refused" && "LK-10" in it.message })
            license.close()
        }
    }

    @Test
    fun `switching keys shares the original rounds and deadline`() = client(folder) {
        val product = server.product(endpoints = listOf("https://one.invalid", "https://two.invalid"))
        val actual = SculkLicensingProvider(server)
        server.refuse("product_mismatch", "LK-14")
        provider.sequence(LicenseProvider { actual.validate(it).also { server.hang() } })
        start(configKeys(), product).expect(LicenseCode.LK_05)
        val requests = provider.requests
        assertEquals(listOf("one", "one", "two", "one", "two"), requests.map { it.endpoint.host.substringBefore('.') })
        assertTrue(requests.drop(1).all { it.key != requests.first().key })
        assertEquals(15000L, scheduler.currentTime)
        assertEquals(2, log.count { "in time" in it })
    }

    @Test
    fun `a released installation cannot switch keys to take another place`() = client(folder) {
        val license = start(configKeys()).getOrThrow()
        server.refuse("install_deactivated", "LK-40", 409)
        license.recheck().expect(LicenseCode.LK_40)
        license.recheck().expect(LicenseCode.LK_40)
        assertEquals(2, provider.requests.size)
        assertTrue(provider.requests.all { it.key == provider.requests.first().key })
    }

    @Test
    fun `a refusal leaves a different keys receipt usable`() = client(folder) {
        val configured = configKeys()
        rejectFirst("key_revoked")
        val license = start(configured).getOrThrow()
        val saved = lease.readText()
        license.close()
        server.refuse("key_suspended", "LK-11")
        start().expect(LicenseCode.LK_11)
        assertEquals(saved, lease.readText())
        server.failWith(503)
        start().expect(LicenseCode.LK_11)
        start(configured).getOrThrow().close()
    }

    @Test
    fun `an interrupted acceptance remains usable after a different key is refused`() = client(folder) {
        server.refuse("key_suspended", "LK-11")
        start().expect(LicenseCode.LK_11)
        server.accept()
        val diskFull = LeaseStore(folder) { file, bytes ->
            if (file == state) throw IOException()
            replaceFile(file, bytes)
        }
        start(store = diskFull).getOrThrow().close()
        val receipt = lease.readText()
        server.refuse("key_unknown", "LK-10", 404)
        val different = KeySources.embedded(fixtureKey(1))
        start(different).expect(LicenseCode.LK_10)
        assertEquals(receipt, lease.readText())
        server.failWith(503)
        open().close()
        start(different).expect(LicenseCode.LK_10)
    }

    @Test
    fun `missing key explains how to create the actual configuration without writing it`() = client(folder) {
        val path = folder.resolve("settings.yml")
        val key = KeySources.yaml(path)
        start(key).expect(LicenseCode.LK_03)
        assertFalse(path.exists())
        val lines = log.joinToString("\n")
        assertTrue("Create ${path.toAbsolutePath()}" in lines)
        assertTrue(log.any { it.endsWith("license:") })
        assertTrue(log.any { it.endsWith("  key: YOUR-KEY") })
        assertTrue("Replace YOUR-KEY" in lines)
        assertTrue("then restart the server" in lines)
        assertTrue(log.last().contains("Support | LK-03"))
        assertFalse(log.last().contains(path.toString()))
        path.writeText("other: true\n")
        start(key).expect(LicenseCode.LK_03)
        assertTrue(log.any { "Edit ${path.toAbsolutePath()}" in it })
    }

    @Test
    fun `each failed host is explained once by type without text from exceptions`() = client(folder) {
        val urls = listOf("dns", "connect", "tls", "timeout", "wrong").map { "https://$it.invalid" }
        val causes = listOf("name was not found", "connection was refused", "certificate", "in time", "unexpected reply")
        val product = server.product(endpoints = urls)
        val secret = fixtureKey()
        start(
            product = product,
            via = LicenseProvider {
                when (it.endpoint.host.substringBefore('.')) {
                    "dns" -> throw CompletionException(UnknownHostException(secret))
                    "connect" -> throw ConnectException(secret)
                    "tls" -> throw SSLHandshakeException(secret).initCause(CertificateException())
                    "timeout" -> throw HttpTimeoutException(secret)
                    else -> LicenseResponse(200, secret.encodeToByteArray())
                }
            },
        ).expect(LicenseCode.LK_05)
        for ((index, url) in urls.withIndex()) {
            val host = url.removePrefix("https://")
            assertEquals(1, log.count { host in it && causes[index] in it.lowercase() })
        }
        assertFalse(log.any { secret in it })
    }

    @Test
    fun `help is https only and uses the actual code offline and online`() = client(folder) {
        val help = "https://help.invalid/licences"
        server.failWith(503)
        start(product = server.product(helpUrl = help))
        assertTrue(log.any { it.endsWith("Help: $help#lk-05") })
        assertTrue(log.any { it.endsWith("Help: $help#lk-23") })
        server.refuse("future", "LK-88")
        val result = start(product = server.product(helpUrl = help)) as LicenseFailure
        assertTrue(result.describe().endsWith("Help: $help#lk-88"))
        for (url in listOf("http://help.invalid", "https://user@help.invalid", "$help#bad", "file:///help")) {
            assertThrows(IllegalArgumentException::class.java) { server.product(helpUrl = url) }
        }
    }

    @Test
    fun `notice is printed once across restarts and renewals and private details stay out of Doctor`() = client(folder) {
        val note = "Your move is open until Monday."
        val privateNote = "See https://portal.invalid/user at 192.0.2.3"
        server.accept(notices = listOf(note, note, privateNote))
        val first = open()
        first.recheck()
        first.close()
        val second = open()
        server.accept()
        second.recheck()
        val facts = second.facts().findings
        assertEquals(1, log.count { note in it })
        assertTrue(facts.any { note in it.message })
        assertFalse(facts.toString().contains("portal.invalid") || facts.toString().contains("192.0.2.3"))
        assertFalse(state.readText().contains(note))
    }

    @Test
    fun `first request is preceded once by a disclosure matching all transmitted fields`() = client(folder) {
        val source = KeySources.embedded(fixtureKey(), "1234", listOf("first"))
        var firstLines = emptyList<String>()
        val via = LicenseProvider {
            if (provider.requests.isEmpty()) firstLines = log
            provider.validate(it)
        }
        start(source, via = via).getOrThrow().close()
        start(source, via = via).getOrThrow().close()
        val request = provider.requests.first()
        val wire = Json.parseToJsonElement(request.body().decodeToString()).jsonObject
        val expected = mapOf(
            "v" to "protocol", "key" to "licence key", "product" to "plugin", "version" to "plugin version",
            "install_id" to "install ID", "nonce" to "request number", "ts" to "time",
            "lib" to "library", "platform" to "platform", "mc" to "server version", "java" to "Java", "os" to "OS family",
            "user" to "buyer ID", "n" to "download codes",
        )
        val names = wire.keys - setOf("client", "build") + wire.obj("client").keys + wire.obj("build").keys
        assertEquals(expected.keys, names)
        val line = firstLines.single()
        assertTrue(request.endpoint.host in line)
        for (name in names) assertTrue(expected.getValue(name) in line, name)
        assertEquals(1, log.count { it == line })
        assertFalse("1234" in line || fixtureKey() in line)
    }
}

internal fun ClientFixture.withRequestId(id: String) = LicenseProvider { request ->
    val reply = provider.validate(request)
    LicenseResponse(reply.status, reply.bytes, reply.retryAfter, id)
}

internal fun ClientFixture.configKeys(): KeySource {
    val path = folder.resolve("settings.yml")
    path.writeText("license:\n  key: \"${fixtureKey(1)}\"\n")
    return KeySources.firstOf(sources, KeySources.yaml(path))
}

internal fun ClientFixture.rejectFirst(code: String) {
    server.refuse(code, "LK-10", message = "Use a current key.")
    provider.sequence(LicenseProvider { SculkLicensingProvider(server).validate(it).also { server.accept() } })
}
