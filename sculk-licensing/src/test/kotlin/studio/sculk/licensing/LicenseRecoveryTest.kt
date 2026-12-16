@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package studio.sculk.licensing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeLicenseProvider
import studio.sculk.testkit.FakeRuntime
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal class LicenseRecoveryTest {
    @TempDir
    lateinit var folder: Path

    @Test
    fun `a silent first endpoint leaves time for the other endpoint`() = client(folder) {
        val product = server.product(endpoints = listOf("https://one.invalid", "https://two.invalid"))
        provider.sequence(LicenseProvider { awaitCancellation() })
        start(product = product).getOrThrow()
        assertEquals(listOf("one.invalid", "two.invalid"), provider.requests.map { it.endpoint.host })
        assertTrue(scheduler.currentTime in 1..5000L)
    }

    @Test
    fun `retry after longer than startup ends the only endpoint`() = client(folder) {
        provider.sequence(LicenseProvider { LicenseResponse(503, retryAfter = 30.seconds) })
        start().expect(LicenseCode.LK_05)
        assertEquals(0L, scheduler.currentTime)
        assertEquals(1, provider.requests.size)
    }

    @Test
    fun `only the endpoint asking to wait is skipped when another remains`() = client(folder) {
        val product = server.product(endpoints = listOf("https://one.invalid", "https://two.invalid"))
        provider.sequence(
            LicenseProvider { LicenseResponse(503, retryAfter = 30.seconds) },
            LicenseProvider { LicenseResponse(502) },
        )
        start(product = product).getOrThrow()
        assertEquals(listOf("one.invalid", "two.invalid", "two.invalid"), provider.requests.map { it.endpoint.host })
        assertTrue(scheduler.currentTime in 2400L..3600L)
    }

    @Test
    fun `a damaged install record reuses the verified receipt id`() = client(folder) {
        open().close()
        val id = provider.requests.single().installId
        install.writeText("damaged")
        server.failWith(503)
        open().close()
        assertTrue(provider.requests.all { it.installId == id })
        assertTrue(install.readText().contains("id=$id"))
    }

    @Test
    fun `an unreadable install is left alone and a signed receipt supplies the id`() = client(folder) {
        open().close()
        val id = provider.requests.single().installId
        install.deleteExisting()
        install.createDirectory()
        val writes = mutableListOf<Path>()
        val store = LeaseStore(folder) { path, bytes ->
            writes.add(path)
            replaceFile(path, bytes)
        }
        server.failWith(503)
        start(store = store).getOrThrow().close()
        assertFalse(install in writes)
        assertTrue(provider.requests.all { it.installId == id })
        assertEquals(1, log.count { "could not read" in it.lowercase() })
    }

    @Test
    fun `a state read error never permits overwriting the file`() = client(folder) {
        open().close()
        state.deleteExisting()
        state.createDirectory()
        val writes = mutableListOf<Path>()
        val store = LeaseStore(folder) { path, bytes ->
            writes.add(path)
            replaceFile(path, bytes)
        }
        val license = start(store = store).getOrThrow()
        license.recheck()
        assertFalse(state in writes)
        assertEquals(1, log.count { "could not read" in it.lowercase() })
    }

    private fun ClientFixture.twoKeys(): KeySource {
        val path = folder.resolve("key.txt")
        path.writeText(fixtureKey(1))
        return KeySources.firstOf(sources, KeySources.file(path))
    }

    @Test
    fun `retired download key still has grace if its replacement gets no answer`() = client(folder) {
        val first = open()
        first.close()
        val actual = SculkLicensingProvider(server)
        server.refuse("key_revoked", "LK-12")
        provider.sequence(LicenseProvider { actual.validate(it).also { server.failWith(503) } })
        val fallback = start(keys = twoKeys()).getOrThrow()
        assertEquals(first.fingerprint, fallback.fingerprint)
        assertNotEquals(provider.requests.first().key, provider.requests.last().key)
        server.accept()
        fallback.recheck().getOrThrow()
        assertEquals(LicenseSource.FILE, fallback.origin)
    }

    @Test
    fun `refusing both keys retires even a surviving lease of the first key`() = client(folder) {
        open().close()
        val store = LeaseStore(folder) { path, bytes ->
            if (path == lease && bytes == null) throw IOException()
            replaceFile(path, bytes)
        }
        val chain = twoKeys()
        val actual = SculkLicensingProvider(server)
        server.refuse("key_revoked", "LK-12")
        provider.sequence(LicenseProvider { actual.validate(it).also { server.refuse("key_suspended", "LK-11") } })
        start(keys = chain, store = store).expect(LicenseCode.LK_11)
        server.failWith(503)
        start(keys = chain).expect(LicenseCode.LK_11)
        start().expect(LicenseCode.LK_05)
    }

    @Test
    fun `a full disk on a later boot does not undo an online renewal of an expired lease`() = client(folder) {
        open().close()
        clock.advance(74.hours)
        start(store = LeaseStore(folder) { _, _ -> throw IOException() }).getOrThrow()
        assertTrue(log.any { "Could not save license.lease" in it })
    }

    @Test
    fun `after checks end missing runtime verification allows startup without a verdict`() = client(folder) {
        val product = server.product(checksEnd = clock.now())
        start(product = product, runtimeCheck = { SculkFailure.OperationFailed("verify", IllegalStateException()) }).getOrThrow()
        assertTrue(log.any { "period" in it })
    }

    @Test
    fun `after checks end a read only first install allows startup but a verified refusal wins`() = client(folder) {
        val product = server.product(checksEnd = clock.now())
        fun readOnly() = LeaseStore(folder) { _, _ -> throw IOException() }
        server.failWith(503)
        start(product = product, store = readOnly()).getOrThrow().close()
        server.refuse("key_suspended", "LK-11")
        start(product = product, store = readOnly()).expect(LicenseCode.LK_11)
    }

    @Test
    fun `manual refusal reports the code while the plugin keeps running`() = client(folder) {
        val license = open()
        server.refuse("key_suspended", "LK-11")
        license.recheck().expect(LicenseCode.LK_11)
        assertFalse(runtime.scope.isClosed)
        server.accept()
        license.recheck().getOrThrow()
    }

    @Test
    fun `verified hints keep owner guidance and suppress sensitive text`() = client(folder) {
        val hint = "Review this network at https://portal.invalid."
        server.refuse("activation_limit", "LK-16", 409, hint)
        assertEquals("[LK-16] $hint", (start() as LicenseFailure).describe())
        for (unsafe in listOf(fixtureKey(), "line\nbreak", "x".repeat(90))) {
            server.refuse("activation_limit", "LK-16", 409, unsafe)
            assertFalse((start() as LicenseFailure).describe().contains(unsafe))
        }
    }

    @Test
    fun `verified owner hint is filtered and unknown refusal references round trip`() = client(folder) {
        server.refuse("future_refusal", "LK-88")
        val failure = start() as LicenseFailure
        assertTrue("LK-88" in failure.message)
        assertEquals(LicenseCode.UNKNOWN_REFUSAL, failure.code)
        assertEquals("[LK-88] Contact support.", failure.describe())
        server.failWith(503)
        val offline = start() as LicenseFailure
        assertTrue("LK-88" in offline.message)
        assertTrue("unreachable" in offline.hint.orEmpty())
    }

    @Test
    fun `stored release while offline explains why the new installation needs a connection`() = client(folder) {
        val license = open()
        license.deactivate().getOrThrow()
        license.close()
        server.failWith(503)
        val failure = start() as LicenseFailure
        assertEquals(LicenseCode.LK_40, failure.code)
        assertTrue("unreachable" in failure.hint.orEmpty())
        assertFalse("Restart to request" in failure.message)
    }

    @Test
    fun `closing while a manual request waits returns Closed to its active caller`() = client(folder) {
        for (release in listOf(false, true)) {
            server.accept()
            val license = open()
            server.hang()
            val operation = CoroutineScope(currentCoroutineContext()).async {
                if (release) license.deactivate() else license.recheck()
            }
            scheduler.runCurrent()
            license.close()
            assertTrue(operation.await() is SculkFailure.Closed)
        }
    }

    @Test
    fun `Doctor shows unsaved renewal and counts hours from the disk receipt`() = client(folder) {
        var full = false
        val store = LeaseStore(folder) { path, bytes ->
            if (full && path == lease) throw IOException()
            replaceFile(path, bytes)
        }
        val license = start(store = store).getOrThrow()
        clock.advance(5.hours)
        full = true
        license.recheck()
        assertTrue(license.facts().findings.any { it.kind == "unsaved" })
        server.failWith(503)
        license.recheck()
        assertTrue(license.facts().findings.any { "67 hours" in it.message })
        server.accept()
        full = false
        license.recheck()
        assertFalse(license.facts().findings.any { it.kind == "unsaved" })
    }

    @Test
    fun `a writer Error reaches the loop catch and logs only once per series`() = client(folder) {
        var fail = false
        val store = LeaseStore(folder) { path, bytes ->
            if (fail) throw NoClassDefFoundError()
            replaceFile(path, bytes)
        }
        val license = start(store = store).getOrThrow()
        fun due() = (checkNotNull(license.facts().next).epochSecond - clock.now().epochSecond).seconds
        repeat(2) { series ->
            fail = true
            advance(due())
            advance(1.minutes)
            assertEquals(series + 1, log.count { "renewal failed" in it.lowercase() })
            fail = false
            advance(1.minutes)
            assertTrue(provider.requests.last().nonce in state.readText())
        }
    }

    @Test
    fun `warning begins two hours before expiry`() = client(folder) {
        val license = open()
        clock.advance(70.hours)
        server.failWith(503)
        license.recheck()
        assertEquals(1, log.count { "two hours" in it })
    }

    @Test
    fun `client fields are bounded for servers proxies and unknown platforms`() = client(folder) {
        val recording = FakeLicenseProvider(SculkLicensingProvider(server))
        val platforms = listOf(
            FakeRuntime.paper() to "paper",
            FakeRuntime.folia() to "paper",
            FakeRuntime.canvas() to "paper",
            FakeRuntime.velocity() to "velocity",
            null to "other",
        )
        for ((platform, kind) in platforms) {
            val exchange = LicenseExchange(
                server.product(),
                LeaseStore(folder),
                clock,
                newId(),
                sources.resolve().getOrThrow(),
                "1." + "x".repeat(80),
                platform,
                recording,
            )
            exchange.ask(false)
            val body = Json.parseToJsonElement(recording.requests.last().body().decodeToString()).jsonObject
            assertEquals(32, body.text("version").length)
            val info = body.obj("client")
            assertEquals(kind, info.text("platform"))
            assertTrue(info.text("java").length in 1..16)
            assertTrue(info.text("mc").length <= 16)
        }
    }
}
