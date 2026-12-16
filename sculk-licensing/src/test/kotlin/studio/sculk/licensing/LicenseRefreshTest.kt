@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package studio.sculk.licensing

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeLicenseProvider
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal class LicenseRefreshTest {
    @TempDir
    lateinit var folder: Path

    private fun ClientFixture.next(license: License): Duration {
        val time = checkNotNull(license.facts().next)
        return (time.epochSecond - clock.now().epochSecond).seconds
    }

    @Test
    fun `every refusal keeps the running plugin alive and the next offline start remembers the code`() = client(folder) {
        val codes = listOf(
            "key_unknown", "key_suspended", "key_revoked", "key_expired", "product_mismatch", "version_not_entitled",
            "activation_limit", "activation_restricted", "blocked", "activation_blocked", "install_deactivated",
        )
        for ((index, code) in codes.withIndex()) {
            server.accept()
            val license = open()
            val lk = if (index == 10) "LK-40" else "LK-${index + 10}"
            server.refuse(code, lk)
            advance(next(license))
            assertFalse(runtime.scope.isClosed)
            assertTrue(license.facts().findings.any { it.kind == "refused" && lk in it.message })
            assertTrue(log[log.lastIndex - 1].contains("keeps running"))
            assertTrue("Support | $lk |" in log.last())
            assertFalse(lease.exists())
            assertTrue("refused=$lk" in state.readText())
            server.failWith(503)
            start().expect(LicenseCode.from(lk))
            if (index != 10) {
                server.accept()
                advance(next(license))
                assertTrue(lease.exists())
                assertTrue(license.facts().findings.any { it.kind == "validated" })
            }
            license.close()
        }
    }

    @Test
    fun `both forms of deactivation stop every request until a new install`() = client(folder) {
        for (manual in listOf(true, false)) {
            server.accept()
            val license = open()
            val id = provider.requests.last().installId
            if (manual) {
                license.deactivate().getOrThrow()
            } else {
                server.refuse("install_deactivated", "LK-40")
                advance(next(license))
            }
            val count = provider.requests.size
            assertFalse(install.exists())
            assertFalse(lease.exists())
            license.recheck().expect(LicenseCode.LK_40)
            license.deactivate().expect(LicenseCode.LK_40)
            advance(24.hours)
            assertEquals(count, provider.requests.size)
            license.close()
            server.accept()
            open().close()
            assertTrue(provider.requests.last().installId != id)
        }
    }

    @Test
    fun `errors exceptions silence and disk failure never kill the loop`() = client(folder) {
        var full = false
        val store = LeaseStore(folder) { target, bytes ->
            if (full) throw IOException()
            replaceFile(target, bytes)
        }
        val license = start(store = store).getOrThrow()
        provider.sequence(
            LicenseProvider { throw NoClassDefFoundError() },
            LicenseProvider { throw IOException() },
            LicenseProvider { throw CancellationException() },
            LicenseProvider { kotlinx.coroutines.awaitCancellation() },
        )
        repeat(4) {
            advance(next(license))
            if (it == 3) advance(15.seconds)
            assertEquals(it + 2, provider.requests.size)
        }
        full = true
        advance(next(license))
        assertTrue(log.any { "Could not save license.lease" in it })
        full = false
        advance(next(license))
        assertEquals(7, provider.requests.size)
        assertTrue(provider.requests.last().nonce in state.readText())
    }

    @Test
    fun `jitter backoff retry after and outage log transitions`() = client(folder) {
        val license = open()
        val intervals = mutableSetOf<Duration>()
        repeat(8) {
            val interval = next(license)
            assertTrue(interval in 17280.seconds..25920.seconds)
            intervals += interval
            advance(interval)
        }
        assertTrue(intervals.size > 1)
        val linesBeforeOutage = log.size
        server.failWith(503)
        license.recheck()
        for (minutes in listOf(1, 2, 4, 8, 16, 32, 60, 60)) {
            assertEquals(minutes.minutes, next(license))
            advance(minutes.minutes)
        }
        assertEquals(linesBeforeOutage + 1, log.size)
        advance(68.hours)
        assertTrue(license.facts().findings.any { it.kind == "overdue" })
        assertEquals(1, log.count { "within two hours" in it })
        advance(2.hours)
        advance(2.hours)
        assertEquals(1, log.count { "has expired" in it })
        assertTrue(license.facts().findings.any { it.kind == "lapsed" })
        server.accept()
        advance(1.hours)
        assertEquals(1, log.count { "renewed" in it })
        server.failWith(429, 45.minutes)
        license.recheck()
        assertEquals(45.minutes, next(license))
        server.failWith(429, 6.hours)
        advance(45.minutes)
        assertEquals(1.hours, next(license))
    }

    @Test
    fun `manual work is serialized with refresh and never creates a second loop`() = client(folder) {
        var active = 0
        var peak = 0
        val slow = LicenseProvider {
            peak = maxOf(peak, ++active)
            try {
                delay(1.seconds)
                SculkLicensingProvider(server).validate(it)
            } finally {
                active--
            }
        }
        val recorded = FakeLicenseProvider(slow)
        val license = start(via = recorded).getOrThrow()
        val scope = CoroutineScope(currentCoroutineContext())
        advance(next(license))
        val recheck = scope.async { license.recheck() }
        advance(2.seconds)
        recheck.await().getOrThrow()
        assertEquals(3, recorded.requests.size)
        advance(next(license))
        advance(1.seconds)
        assertEquals(4, recorded.requests.size)
        val check = scope.async { license.recheck() }
        val release = scope.async { license.deactivate() }
        advance(2.seconds)
        check.await().getOrThrow()
        release.await().getOrThrow()
        assertEquals(1, peak)
        assertEquals(6, recorded.requests.size)
    }
}
