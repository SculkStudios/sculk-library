package studio.sculk.licensing

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow
import studio.sculk.io.DurableFiles
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal class LeaseStoreTest {
    @TempDir
    lateinit var folder: Path

    private class Interrupted : Error()

    private suspend fun assertInterrupted(block: suspend () -> Unit) {
        try {
            block()
            error("Write was not interrupted")
        } catch (_: Interrupted) {
            // Simulated process exit at the chosen write boundary.
        }
    }

    private fun fail(path: Path) = LeaseStore(folder) { target, bytes ->
        if (target == path) throw IOException()
        replaceFile(target, bytes)
    }

    @Test
    fun `acceptance interrupted before or after each move uses the committed receipt`() = client(folder) {
        for (step in 0..2) {
            server.refuse("key_suspended", "LK-11")
            start().expect(LicenseCode.LK_11)
            server.accept()
            val exchange = exchange()
            val result = exchange.ask(true)
            val answer = (result.response as Response.Verdict).answer
            var writes = 0
            val store = LeaseStore(folder) { target, bytes ->
                if (writes == step) throw Interrupted()
                replaceFile(target, bytes)
                writes++
                if (writes == step) throw Interrupted()
            }
            store.begin(clock.now().toEpochMilli(), server.product())
            val received = clock.now().epochSecond
            assertInterrupted { store.accept(checkNotNull(result.bytes), received, answer) }
            server.failWith(503)
            clock.advance(1.hours)
            if (step == 0) {
                start().expect(LicenseCode.LK_11)
            } else {
                val license = open()
                assertTrue(state.readText().contains("lease_nonce=${answer.claims.nonce}"))
                assertTrue(state.readText().contains("answer_iat=${answer.claims.iat}"))
                assertTrue(lease.readText().contains("lease_received=$received"))
                assertTrue(license.facts().findings.any { "71 hours" in it.message })
                license.close()
            }
        }
    }

    @Test
    fun `refusal interrupted before or after each write survives a leftover lease`() = client(folder) {
        for (step in 0..2) {
            server.accept()
            open().close()
            val exchange = exchange()
            server.refuse("key_suspended", "LK-11")
            val answer = (exchange.ask(true).response as Response.Verdict).answer
            var writes = 0
            val store = LeaseStore(folder) { target, bytes ->
                if (writes == step) throw Interrupted()
                replaceFile(target, bytes)
                writes++
                if (writes == step) throw Interrupted()
            }
            store.begin(clock.now().toEpochMilli(), server.product())
            assertInterrupted { store.refuse(answer, LicenseCode.LK_11, false, exchange.context()) }
            assertEquals(step < 2, lease.exists())
            server.failWith(503)
            if (step == 0) open().close() else start().expect(LicenseCode.LK_11)
        }
    }

    private suspend fun ClientFixture.exchange(): LicenseExchange {
        val store = LeaseStore(folder)
        val id = checkNotNull(store.begin(clock.now().toEpochMilli(), server.product()))
        return LicenseExchange(server.product(), store, clock, id, sources.resolve().getOrThrow(), "1", null, provider)
    }

    @Test
    fun `disk full on either acceptance write or either refusal write`() = client(folder) {
        server.refuse("key_suspended", "LK-11")
        start().expect(LicenseCode.LK_11)
        server.accept()
        start(store = fail(lease)).getOrThrow().close()
        server.failWith(503)
        start().expect(LicenseCode.LK_11)
        server.accept()
        start(store = fail(state)).getOrThrow().close()
        server.failWith(503)
        open().close()
        server.refuse("key_suspended", "LK-11")
        start(store = fail(lease)).expect(LicenseCode.LK_11)
        assertTrue(lease.exists())
        server.failWith(503)
        start().expect(LicenseCode.LK_11)
        server.accept()
        open().close()
        server.refuse("key_suspended", "LK-11")
        start(store = fail(state)).expect(LicenseCode.LK_11)
        assertFalse(lease.exists())
        server.failWith(503)
        start().expect(LicenseCode.LK_05)
    }

    @Test
    fun `refusal uses the actual file nonce after a failed renewal state write`() = client(folder) {
        var full = false
        val store = LeaseStore(folder) { path, bytes ->
            if ((full && path == state) || (bytes == null && path == lease)) throw IOException()
            replaceFile(path, bytes)
        }
        val license = start(store = store).getOrThrow()
        val old = state.readText()
        full = true
        license.recheck().getOrThrow()
        val nonce = provider.requests.last().nonce
        assertEquals(old, state.readText())
        full = false
        server.refuse("key_suspended", "LK-11")
        license.recheck()
        license.close()
        assertTrue(lease.exists())
        assertTrue(state.readText().contains("lease_nonce=$nonce"))
        server.failWith(503)
        start().expect(LicenseCode.LK_11)
    }

    @Test
    fun `unreadable lease falls back to the running nonce or saved nonce`() = client(folder) {
        for (running in listOf(true, false)) {
            server.accept()
            var full = false
            val store = LeaseStore(folder) { target, bytes ->
                if ((target == state && full) || (target == lease && bytes == null)) throw IOException()
                replaceFile(target, bytes)
            }
            val license = start(store = store).getOrThrow()
            if (running) {
                full = true
                license.recheck()
                full = false
            } else {
                license.close()
            }
            val nonce = provider.requests.last().nonce
            val saved = lease.readBytes()
            lease.writeBytes(byteArrayOf())
            server.refuse("key_suspended", "LK-11")
            if (running) {
                license.recheck()
                license.close()
            } else {
                start(store = fail(lease)).expect(LicenseCode.LK_11)
            }
            assertTrue("lease_nonce=$nonce" in state.readText())
            lease.writeBytes(saved)
            server.failWith(503)
            start().expect(LicenseCode.LK_11)
        }
    }

    @Test
    fun `deactivation interrupted before either delete replaces the install on restart`() = client(folder) {
        for (interruptedAt in listOf(lease, install)) {
            server.accept()
            open().close()
            val exchange = exchange()
            val answer = (exchange.ask(false, deactivate = true).response as Response.Verdict).answer
            val store = LeaseStore(folder) { path, bytes ->
                if (path == interruptedAt && bytes == null) throw Interrupted()
                replaceFile(path, bytes)
            }
            store.begin(clock.now().toEpochMilli(), server.product())
            assertInterrupted { store.refuse(answer, LicenseCode.LK_40, true, exchange.context()) }
            assertTrue(install.exists())
            open().close()
            assertTrue(provider.requests.last().installId != exchange.install)
        }
    }

    @Test
    fun `older backup cannot clear a later refusal and a replacement does not inherit it`() = client(folder) {
        val license = open()
        val backup = lease.readBytes()
        clock.advance(1.seconds)
        license.recheck()
        clock.advance(1.seconds)
        server.refuse("key_suspended", "LK-11")
        license.recheck()
        license.close()
        lease.writeBytes(backup)
        server.failWith(503)
        start().expect(LicenseCode.LK_11)
        start(keys = KeySources.embedded(fixtureKey(1))).expect(LicenseCode.LK_05)
    }

    @Test
    fun `fresh online receipt resets a future watermark while offline starts only raise it`() = client(folder) {
        val far = studio.sculk.testkit.FakeClock(clock.now().plusSeconds(1000.days.inWholeSeconds))
        val license = Licensing.start(
            runtime.scope, server.product(), sources, LeaseStore(folder), "1", runtime.logged, provider, far,
            null, kotlinx.coroutines.test.StandardTestDispatcher(scheduler),
        ).getOrThrow()
        license.close()
        server.failWith(503)
        start().expect(LicenseCode.LK_08)
        server.accept()
        open().close()
        assertTrue(state.readText().contains("high_water=${clock.now().epochSecond}"))
        clock.advance(11.minutes)
        server.failWith(503)
        open().close()
        assertTrue(state.readText().contains("high_water=${clock.now().epochSecond}"))
        clock.advance(73.hours)
        start().expect(LicenseCode.LK_06)
    }

    @Test
    fun `repair never restarts an expired lease at the current time`() = client(folder) {
        server.refuse("key_suspended", "LK-11")
        start().expect(LicenseCode.LK_11)
        server.accept()
        val receipt = clock.now().epochSecond
        start(store = fail(state)).getOrThrow().close()
        clock.advance(73.hours)
        server.failWith(503)
        start().expect(LicenseCode.LK_06)
        assertTrue("high_water=$receipt" in state.readText())
        assertFalse("refused=LK-11" in state.readText())
    }

    @Test
    fun `server skew is a warning and later signed timestamps can move backwards`() = client(folder) {
        val ahead = studio.sculk.testkit.FakeClock(clock.now().plusSeconds(13.hours.inWholeSeconds))
        val remote = studio.sculk.testkit.FakeLicenseServer(ahead)
        val product = remote.product()
        val via = SculkLicensingProvider(remote)
        val online = start(product = product, via = via).getOrThrow()
        assertTrue(online.facts().findings.any { it.kind == "clock" && "LK-37" in it.message })
        online.close()
        remote.failWith(503)
        clock.advance(2.hours)
        val offline = start(product = product, via = via).getOrThrow()
        assertTrue(offline.facts().findings.any { "70 hours" in it.message })
        offline.close()
        server.refuse("key_suspended", "LK-11")
        start().expect(LicenseCode.LK_11)
        assertTrue("answer_iat=${clock.now().epochSecond}" in state.readText())
    }

    @Test
    fun `first install needs writable storage and provider check runs exactly once with cause retained`() = client(folder) {
        assertTrue(start(store = fail(install)) is LicenseBroken)
        assertTrue(provider.requests.isEmpty())
        val cause = IllegalStateException()
        var checks = 0
        val missing = {
            checks++
            SculkFailure.OperationFailed("verify", cause)
        }
        assertSame(cause, (start(runtimeCheck = missing) as LicenseBroken).cause)
        assertEquals(1, checks)
        open().close()
        start(runtimeCheck = missing).getOrThrow().close()
        start(store = fail(lease)).getOrThrow().close()
        assertEquals(2, checks)
        for (file in listOf(install, lease, state)) {
            if (Files.getFileStore(file).supportsFileAttributeView("posix")) {
                assertEquals(DurableFiles.OWNER_ONLY, Files.getPosixFilePermissions(file))
            }
        }
    }
}
