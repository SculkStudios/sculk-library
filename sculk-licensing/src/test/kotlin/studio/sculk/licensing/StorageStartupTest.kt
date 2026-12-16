@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package studio.sculk.licensing

import kotlinx.coroutines.delay
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkResult
import studio.sculk.getOrThrow
import java.nio.file.AccessDeniedException
import java.nio.file.Path
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

internal class StorageStartupTest {
    @TempDir
    lateinit var folder: Path

    @Test
    fun `renewal restores the missing installation file`() = restoreOnRenewal(false)

    @Test
    fun `renewal restores the deleted data folder`() = restoreOnRenewal(true)

    private fun restoreOnRenewal(wholeFolder: Boolean) = client(folder) {
        val running = open()
        val id = provider.requests.single().installId
        install.deleteExisting()
        if (wholeFolder) {
            lease.deleteExisting()
            state.deleteExisting()
            folder.deleteExisting()
        }
        running.recheck().getOrThrow()
        running.close()
        assertTrue("id=$id\n" in install.readText())
        assertTrue("lease_nonce=${provider.requests.last().nonce}" in state.readText())
        server.failWith(503)
        open().close()
        assertTrue(provider.requests.all { it.installId == id })
    }

    @Test
    fun `refusal persists after the installation file disappears`() = client(folder) {
        val running = open()
        val id = provider.requests.single().installId
        install.deleteExisting()
        server.refuse("key_suspended", "LK-11")
        running.recheck().expect(LicenseCode.LK_11)
        running.close()
        assertTrue("refused=LK-11" in state.readText())
        assertTrue("id=$id\n" in install.readText())
        server.failWith(503)
        start().expect(LicenseCode.LK_11)
    }

    @Test
    fun `a late renewal never restores an installation removed by another handle`() = client(folder) {
        val running = open()
        open().deactivate().getOrThrow()
        val removed = state.readText()
        running.recheck().getOrThrow()
        assertFalse(install.exists())
        assertFalse(lease.exists())
        assertEquals(removed, state.readText())
    }

    @Test
    fun `deadline during a replacement receipt write keeps the verified refusal`() = client(folder) {
        start(KeySources.embedded(fixtureKey(1))).getOrThrow().close()
        clock.advance(1.hours)
        server.refuse("install_deactivated", "LK-40", 409)
        var busy = true
        val store = LeaseStore(folder) { path, bytes ->
            if (path == state && busy) {
                busy = false
                throw AccessDeniedException(path.toString())
            }
            replaceFile(path, bytes)
        }
        val via = LicenseProvider {
            if (scheduler.currentTime == 0L) {
                LicenseResponse(503, retryAfter = 14.seconds)
            } else {
                delay(995)
                provider.validate(it)
            }
        }
        start(configKeys(), store = store, via = via).expect(LicenseCode.LK_40)
        assertFalse(busy)
        assertEquals(15000L, scheduler.currentTime)
        assertTrue("refused=LK-40" in state.readText())
    }

    @Test
    fun `two simultaneous first starts share one complete installation`() {
        Executors.newFixedThreadPool(2).use { pool ->
            val passed = (1..200).count { round ->
                val directory = folder.resolve("$round").createDirectory()
                val barrier = CyclicBarrier(2)
                val ids = List(2) {
                    pool.submit<String?> {
                        var id: String? = null
                        client(directory) {
                            barrier.await(10, TimeUnit.SECONDS)
                            if (start() is SculkResult.Success) id = provider.requests.single().installId
                        }
                        id
                    }
                }.map { it.get(30, TimeUnit.SECONDS) }
                val disk = directory.resolve("license.install")
                ids.first() != null && ids.distinct().size == 1 && "id=${ids.first()}\n" in disk.readText() &&
                    directory.listDirectoryEntries("*.tmp").isEmpty()
            }
            println("Shared first starts: $passed/200")
            assertEquals(200, passed)
        }
    }

    @Test
    fun `only the three licence files are required for startup and renewal`() = client(folder) {
        val running = open()
        val first = lease.readText()
        running.recheck().getOrThrow()
        assertNotEquals(first, lease.readText())
        assertEquals(setOf(install, lease, state), folder.listDirectoryEntries().toSet())
    }

    private fun readOnly() = LeaseStore(folder) { path, _ -> throw AccessDeniedException(path.toString()) }

    @Test
    fun `unwritable folder on first start names the file and sends nothing`() = client(folder) {
        assertTrue(start(store = readOnly()) is LicenseBroken)
        assertTrue(provider.requests.isEmpty())
        assertTrue(log.any { "license.install" in it })
        assertTrue(log.none { "free space" in it })
        assertTrue(log.last().endsWith("cause storage"))
    }

    @Test
    fun `unwritable folder still permits an existing online and offline start`() = client(folder) {
        open().close()
        val before = lease.readText()
        start(store = readOnly()).getOrThrow().close()
        server.failWith(503)
        start(store = readOnly()).getOrThrow().close()
        assertEquals(before, lease.readText())
        assertTrue(log.any { "license.lease" in it })
        assertTrue(log.none { "free space" in it })
    }

    @Test
    fun `a refusal with a failed state write identifies storage in support`() = client(folder) {
        open().close()
        server.refuse("key_revoked", "LK-12")
        start(store = readOnly()).expect(LicenseCode.LK_12)
        assertTrue(log.any { "license.state" in it })
        assertTrue(log.last().endsWith("cause storage"))
    }

    @Test
    fun `first verified lease runs despite a failed save and retries on renewal with one warning`() = client(folder) {
        var blocked = true
        val store = LeaseStore(folder) { path, bytes ->
            if (blocked && path == lease) throw AccessDeniedException(path.toString())
            replaceFile(path, bytes)
        }
        val running = start(store = store).getOrThrow()
        running.recheck().getOrThrow()
        assertFalse(lease.exists())
        assertTrue(running.facts().findings.any { it.kind == "unsaved" })
        assertEquals(1, log.count { "license.lease" in it })
        assertTrue(log.none { "free space" in it })
        blocked = false
        running.recheck().getOrThrow()
        assertTrue(running.facts().findings.none { it.kind == "unsaved" })
        server.failWith(503)
        open().close()
    }

    @Test
    fun `short sharing violations retry each file and deletion within half a second`() = client(folder) {
        val attempts = mutableMapOf<Pair<Path, Boolean>, Int>()
        val store = LeaseStore(folder) { path, bytes ->
            val key = path to (bytes == null)
            if (attempts.merge(key, 1, Int::plus)!! <= 2) throw AccessDeniedException(path.toString())
            replaceFile(path, bytes)
        }
        val running = start(store = store).getOrThrow()
        assertTrue(scheduler.currentTime in 1..1500)
        assertTrue(lease.exists())
        val before = scheduler.currentTime
        running.deactivate().getOrThrow()
        assertTrue(scheduler.currentTime - before in 1..1000)
        assertFalse(install.exists())
        assertFalse(lease.exists())
        assertTrue(log.none { "Could not" in it })
    }

    @Test
    fun `verified receipt replaces one that stays unreadable right up to the move`() = client(folder) {
        lease.createDirectory()
        val store = LeaseStore(folder) { path, bytes ->
            if (path == lease) lease.deleteExisting()
            replaceFile(path, bytes)
        }
        start(store = store).getOrThrow().close()
        server.failWith(503)
        open().close()
    }

    @Test
    fun `late acceptance cannot replace a receipt when just the installation has changed`() = client(folder) {
        val running = open()
        install.writeText("format=1\nid=${newId()}\n")
        val before = listOf(lease, state).map { it.readText() }
        running.recheck().getOrThrow()
        assertEquals(before, listOf(lease, state).map { it.readText() })
        assertTrue(running.facts().findings.any { it.kind == "unsaved" })
    }

    @Test
    fun `late removal with only the installation changed touches nothing`() = client(folder) {
        val running = open()
        install.writeText("format=1\nid=${newId()}\n")
        val files = listOf(install, lease, state)
        val before = files.map { it.readText() }
        server.refuse("install_deactivated", "LK-40", 409)
        running.recheck().expect(LicenseCode.LK_40)
        assertEquals(before, files.map { it.readText() })
    }

    @Test
    fun `ordinary refusal cannot retire a different installation's receipt by itself`() = client(folder) {
        val running = open()
        val original = install.readText()
        install.deleteExisting()
        lease.deleteExisting()
        open().close()
        install.writeText(original)
        val files = listOf(install, lease, state)
        val before = files.map { it.readText() }
        server.refuse("key_revoked", "LK-12")
        running.recheck().expect(LicenseCode.LK_12)
        assertEquals(before, files.map { it.readText() })
    }

    @Test
    fun `refusal rechecks the receipt after a sharing conflict before replacing state`() = client(folder) {
        var replacement: String? = null
        val store = LeaseStore(folder) { path, bytes ->
            val swap = replacement
            if (path == state && swap != null) {
                replacement = null
                lease.writeText(swap)
                throw AccessDeniedException(path.toString())
            }
            replaceFile(path, bytes)
        }
        open().close()
        val other = lease.readText()
        install.deleteExisting()
        lease.deleteExisting()
        val running = start(store = store).getOrThrow()
        val original = state.readText()
        replacement = other
        server.refuse("key_revoked", "LK-12")
        running.recheck().expect(LicenseCode.LK_12)
        assertEquals(other, lease.readText())
        assertEquals(original, state.readText())
    }

    @Test
    fun `partial restore records removal of the named installation despite a newer unrelated receipt`() = client(folder) {
        open().close()
        val original = install.readText()
        val removed = provider.requests.single().installId
        install.deleteExisting()
        lease.deleteExisting()
        open().close()
        val unrelated = lease.readText()
        val unrelatedId = provider.requests.last().installId
        install.writeText(original)
        server.refuse("install_deactivated", "LK-40", 409)
        start().expect(LicenseCode.LK_40)
        assertEquals(unrelated, lease.readText())
        assertTrue("removed_install=$removed" in state.readText())
        assertFalse(install.exists())
        server.accept()
        open().close()
        assertNotEquals(removed, provider.requests.last().installId)
        assertNotEquals(unrelatedId, provider.requests.last().installId)
    }

    @Test
    fun `recheck ownership after saving removal before deleting either file`() = client(folder) {
        val replacement = "format=1\nid=${newId()}\n"
        val store = LeaseStore(folder) { path, bytes ->
            replaceFile(path, bytes)
            if (path == state && "refused=LK-40" in state.readText()) install.writeText(replacement)
        }
        val running = start(store = store).getOrThrow()
        val receipt = lease.readText()
        running.deactivate().getOrThrow()
        assertEquals(replacement, install.readText())
        assertEquals(receipt, lease.readText())
    }

    @Test
    fun `an owner change between the final check and move repairs on the next connected start`() = client(folder) {
        val next = newId()
        var race = false
        val store = LeaseStore(folder) { path, bytes ->
            if (race && path == lease) install.writeText("format=1\nid=$next\n")
            replaceFile(path, bytes)
        }
        val running = start(store = store).getOrThrow()
        race = true
        running.recheck().getOrThrow()
        running.close()
        open().close()
        assertEquals(next, provider.requests.last().installId)
        server.failWith(503)
        open().close()
        assertEquals(next, provider.requests.last().installId)
    }

    @Test
    fun `renewal cannot switch even when the configured key owns the saved receipt`() = client(folder) {
        start(KeySources.embedded(fixtureKey(1))).getOrThrow().close()
        val configured = lease.readText()
        val running = start(configKeys()).getOrThrow()
        assertEquals(LicenseSource.EMBEDDED, running.origin)
        lease.writeText(configured)
        val count = provider.requests.size
        server.refuse("install_deactivated", "LK-40", 409)
        running.recheck().expect(LicenseCode.LK_40)
        running.recheck().expect(LicenseCode.LK_40)
        assertEquals(count + 1, provider.requests.size)
    }
}
