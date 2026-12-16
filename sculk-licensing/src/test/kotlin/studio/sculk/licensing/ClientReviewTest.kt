@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package studio.sculk.licensing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.getOrThrow
import java.net.ConnectException
import java.net.UnknownHostException
import java.net.http.HttpTimeoutException
import java.nio.file.Path
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import kotlin.io.path.appendText
import kotlin.io.path.createDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.hours

internal class ClientReviewTest {
    @TempDir
    lateinit var folder: Path

    @Test
    fun `an unreadable receipt at startup does not prevent a later verified renewal`() = client(folder) {
        open().close()
        lease.deleteExisting()
        lease.createDirectory()
        val running = open()
        lease.deleteExisting()
        running.recheck().getOrThrow()
        running.close()
        assertTrue(lease.exists())
        server.failWith(503)
        open().close()
    }

    @Test
    fun `a brief read failure is retried before choosing an identity`() = client(folder) {
        open().close()
        val id = provider.requests.single().installId
        val bytes = install.readText()
        lease.deleteExisting()
        install.deleteExisting()
        install.createDirectory()
        val restore = CoroutineScope(currentCoroutineContext()).async {
            delay(10)
            install.deleteExisting()
            install.writeText(bytes)
        }
        open().close()
        restore.await()
        assertEquals(id, provider.requests.last().installId)
        assertEquals(bytes, install.readText())
        assertTrue(log.none { "Could not read" in it })
    }

    @Test
    fun `late removal of an earlier install cannot retire the new one in a shared folder`() = client(folder) {
        val old = open()
        val id = provider.requests.single().installId
        install.deleteExisting()
        lease.deleteExisting()
        open().close()
        assertTrue(provider.requests.last().installId != id)
        val files = listOf(install, lease, state)
        val before = files.map { it.readText() }
        server.refuse("install_deactivated", "LK-40", 409)
        old.recheck().expect(LicenseCode.LK_40)
        assertTrue(files.all { it.exists() })
        assertEquals(before, files.map { it.readText() })
        server.failWith(503)
        open().close()
    }

    @Test
    fun `boot can try the configured owner of a receipt after a removed download install`() = client(folder) {
        val configured = KeySources.embedded(fixtureKey(1))
        start(configured).getOrThrow().close()
        val id = provider.requests.single().installId
        val actual = SculkLicensingProvider(server)
        server.refuse("install_deactivated", "LK-40", 409)
        provider.sequence(LicenseProvider { actual.validate(it).also { server.accept() } })
        val license = start(configKeys()).getOrThrow()
        assertEquals(LicenseSource.YAML, license.origin)
        assertEquals(3, provider.requests.size)
        assertTrue(provider.requests.all { it.installId == id })
        assertTrue(license.facts().findings.any { it.kind == "download-refused" && "LK-40" in it.message })
        license.close()
        server.failWith(503)
        start(configKeys()).getOrThrow().close()
    }

    @Test
    fun `removal stays final without a verified receipt for the replacement`() = client(folder) {
        for (existing in listOf(false, true)) {
            server.accept()
            if (existing) open().close()
            val before = provider.requests.size
            server.refuse("install_deactivated", "LK-40", 409)
            start(configKeys()).expect(LicenseCode.LK_40)
            assertEquals(before + 1, provider.requests.size)
        }
    }

    @Test
    fun `long notices are shortened and only the first three are kept online and on disk`() = client(folder) {
        val prefix = "Move open. ".repeat(22).take(199)
        server.accept(notices = listOf(prefix + "\uD83D\uDE00later", "Second", "Third", "Fourth"))
        open().close()
        assertTrue(log.any { it.endsWith(prefix.trimEnd()) })
        assertTrue(log.none { "Fourth" in it || "later" in it || it.last().isHighSurrogate() })
        server.failWith(503)
        val notes = open().facts().findings.filter { it.kind == "notice" }.map { it.message }
        assertEquals(listOf(prefix.trimEnd(), "Second", "Third"), notes)
    }

    @Test
    fun `download refusal is explained even when a configured key works`() = client(folder) {
        rejectFirst("key_revoked")
        start(configKeys()).getOrThrow()
        assertEquals("[Example] [LK-10] The key in this download was refused. Using the key from the plugin configuration.", log.last())
    }

    @Test
    fun `the deciding key owns the support reference with both refusal codes`() = client(folder) {
        val actual = SculkLicensingProvider(server)
        server.refuse("key_revoked", "LK-12")
        provider.sequence(LicenseProvider { actual.validate(it).also { server.refuse("key_suspended", "LK-11") } })
        start(configKeys()).expect(LicenseCode.LK_11)
        assertTrue(log.any { "[LK-12] The key in this download was refused." in it })
        assertTrue(log.any { "[LK-11] Contact support." in it })
        assertTrue("Support | LK-11 | example 1.2.3 | key b4854ff5c1e8 | config |" in log.last())
        assertTrue("download LK-12" in log.last())
    }

    @Test
    fun `a TLS cut off or timeout gives the host and port without blaming a certificate`() = client(folder) {
        for (problem in listOf(SSLHandshakeException("certificate"), HttpTimeoutException("timeout"))) {
            val before = log.size
            start(via = LicenseProvider { throw problem }).expect(LicenseCode.LK_05)
            val lines = log.drop(before)
            assertTrue(lines.none { "certificate" in it })
            assertTrue(lines.any { "Ask your host to allow outbound HTTPS (port 443) to license.invalid." in it })
        }
    }

    @Test
    fun `the support cause distinguishes network failures and HTTP status`() = client(folder) {
        val failures = mapOf(
            "dns" to UnknownHostException(),
            "refused" to ConnectException(),
            "tls" to SSLHandshakeException("closed"),
            "timeout" to HttpTimeoutException("timeout"),
            "certificate" to SSLHandshakeException("closed").initCause(CertificateException()),
            "http-503" to null,
        )
        for ((name, cause) in failures) {
            start(via = LicenseProvider { if (cause != null) throw cause else LicenseResponse(503) }).expect(LicenseCode.LK_05)
            assertTrue(log.last().endsWith(" | cause $name"), name)
            if (name == "certificate") assertTrue(log.any { "does not trust the certificate" in it })
        }
    }

    @Test
    fun `unreadable identity and receipt name the files and remedy`() = client(folder) {
        install.createDirectory()
        lease.createDirectory()
        val failure = start() as LicenseBroken
        assertTrue("license.install" in failure.message && "license.lease" in failure.message)
        assertTrue("permissions" in failure.message)
        assertFalse(log.any { "first licence" in it })
        assertTrue(provider.requests.isEmpty())
    }

    @Test
    fun `the example value is never sent as a key`() = client(folder) {
        val path = folder.resolve("settings.yml")
        path.writeText("license:\n  key: YOUR-KEY\n")
        start(KeySources.yaml(path)).expect(LicenseCode.LK_04)
        assertTrue(log.any { "Replace YOUR-KEY" in it })
        assertTrue(provider.requests.isEmpty() && !install.exists())
    }

    @Test
    fun `a byte order mark before the key is removed without a warning`() = client(folder) {
        val path = folder.resolve("key.txt")
        path.writeText("\uFEFF" + fixtureKey())
        start(KeySources.file(path)).getOrThrow().close()
        path.writeText("license:\n  key: \"\uFEFF${fixtureKey()}\"\n")
        start(KeySources.yaml(path)).getOrThrow().close()
        assertEquals(2, provider.requests.size)
        assertTrue(provider.requests.all { KeyFormat.fingerprint(it.key.reveal()) == "866fcd02d4fa" })
        assertFalse(log.any { "[LK-" in it })
    }

    @Test
    fun `a flat license setting explains the two lines without printing the value`() = client(folder) {
        val path = folder.resolve("settings.yml")
        path.writeText("license: ${fixtureKey()}\n")
        start(KeySources.yaml(path)).expect(LicenseCode.LK_04)
        assertTrue(log.any { "two lines" in it })
        assertTrue(log.any { it.endsWith("license:") } && log.any { it.endsWith("  key: YOUR-KEY") })
        assertTrue(log.none { fixtureKey() in it })
        assertTrue(provider.requests.isEmpty())
    }

    @Test
    fun `first boot recovers after a cached name failure inside the same deadline`() = client(folder) {
        val times = mutableListOf<Long>()
        val via = LicenseProvider {
            times += scheduler.currentTime
            if (scheduler.currentTime <= 10000L) throw UnknownHostException()
            provider.validate(it)
        }
        start(via = via).getOrThrow()
        assertEquals(3, times.size)
        assertEquals(0L, times.first())
        assertTrue(times[1] in 2400L..3600L)
        assertTrue(times.last() in 10001L..12000L)
    }

    @Test
    fun `only a usable receipt keeps immediate failures to two rounds`() = client(folder) {
        server.failWith(503)
        start().expect(LicenseCode.LK_05)
        assertTrue(scheduler.currentTime in 8000L..12000L)
        server.accept()
        open().close()
        server.failWith(503)
        val before = scheduler.currentTime
        open().close()
        assertTrue(scheduler.currentTime - before in 2400L..3600L)
        clock.advance(73.hours)
        val later = scheduler.currentTime
        start().expect(LicenseCode.LK_06)
        assertTrue(scheduler.currentTime - later in 8000L..12000L)
    }

    @Test
    fun `outage text is plain and gives restart time in hours`() = client(folder) {
        open().close()
        clock.advance(1.hours)
        server.failWith(503)
        open().close()
        assertTrue(log.last().contains("license.invalid: "))
        assertTrue(log.last().all { it.code in 32..126 })
        assertTrue("This server can still start without a connection for 71 hours." in log.last())
    }

    @Test
    fun `client library version follows the module build within the contract limit`() = client(folder) {
        open().close()
        val wire = Json.parseToJsonElement(provider.requests.single().body().decodeToString()).jsonObject
        val version = checkNotNull(System.getProperty("sculk.licensing.version"))
        val lib = wire.obj("client").text("lib")
        assertEquals("sculk-licensing/$version".take(40), lib)
        assertTrue(lib.length <= 40 && lib.none(Char::isISOControl))
    }

    @Test
    fun `later format one fields survive rewriting every local record`() = client(folder) {
        open().close()
        val files = listOf(install, lease, state)
        for (file in files) file.appendText("future=one=two\n")
        install.writeText(install.readText().replace("id=", "id=broken"))
        open().close()
        for (file in files) {
            assertTrue(file.readText().startsWith("format=1\n"))
            assertTrue("future=one=two\n" in file.readText(), file.fileName.toString())
        }
    }

    @Test
    fun `non UUID request references never appear on the support line`() = client(folder) {
        server.refuse("key_revoked", "LK-12")
        for (id in listOf("not-a-uuid", "019bb123-abcd-7123-8123-0000000000ZZ", "1234\nnext line")) {
            start(via = withRequestId(id)).expect(LicenseCode.LK_12)
            assertTrue(" | request - | " in log.last())
            assertFalse(id in log.last())
        }
    }
}
