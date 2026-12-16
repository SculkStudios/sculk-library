@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package studio.sculk.licensing

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.getOrThrow
import java.net.UnknownHostException
import java.nio.file.Path
import kotlin.io.path.deleteExisting
import kotlin.time.Duration.Companion.seconds

internal class RetryBudgetTest {
    @TempDir
    lateinit var folder: Path

    @Test
    fun `each pause varies within twenty percent and a saved lease skips the last round`() = client(folder) {
        for (saved in listOf(false, true)) {
            if (saved) open().close()
            val times = mutableListOf<Long>()
            val via = LicenseProvider {
                times += scheduler.currentTime
                LicenseResponse(503)
            }
            val samples = List(24) {
                times.clear()
                val before = scheduler.currentTime
                val result = start(via = via)
                if (saved) result.getOrThrow().close() else result.expect(LicenseCode.LK_05)
                assertEquals(if (saved) 2 else 3, times.size)
                assertEquals(before, times.first())
                times.zipWithNext { a, b -> b - a }
            }
            val totals = samples.map { it.sum() }
            println("Saved=$saved, virtual startup ms ${totals.min()}..${totals.max()} (n=${samples.size})")
            for ((index, range) in listOf(2400L..3600L, 5600L..8400L).take(samples.first().size).withIndex()) {
                val pauses = samples.map { it[index] }
                assertTrue(pauses.all { it in range })
                assertTrue(pauses.distinct().size > 1)
            }
        }
    }

    @Test
    fun `cached name failures spread the final requests after expiry`() = client(folder) {
        val via = LicenseProvider { throw UnknownHostException() }
        val samples = List(48) {
            val before = scheduler.currentTime
            start(via = via).expect(LicenseCode.LK_05)
            scheduler.currentTime - before
        }
        assertTrue(samples.all { it in 10001L..12000L })
        assertTrue(samples.distinct().size >= 36, "A shared timer boundary concentrated the retries: $samples")
        println("DNS virtual retry ms ${samples.min()}..${samples.max()} (${samples.distinct().size} distinct of 48)")
    }

    @Test
    fun `a late retry after cannot squeeze two requests into the same instant`() = client(folder) {
        provider.sequence(
            LicenseProvider { LicenseResponse(503, retryAfter = 13.seconds) },
            LicenseProvider { LicenseResponse(503) },
        )
        start().expect(LicenseCode.LK_05)
        assertEquals(2, provider.requests.size)
        assertEquals(13000L, scheduler.currentTime)
    }

    @Test
    fun `retry after counts from receipt and applies again in round two`() = client(folder) {
        val times = mutableListOf<Long>()
        val via = LicenseProvider {
            times += scheduler.currentTime
            when (times.size) {
                1 -> {
                    delay(1.seconds)
                    LicenseResponse(503, retryAfter = 4.seconds)
                }

                2 -> LicenseResponse(503, retryAfter = 9.seconds)

                else -> provider.validate(it)
            }
        }
        start(via = via).getOrThrow()
        assertEquals(listOf(0L, 5000L, 14000L), times)
    }

    @Test
    fun `retry after beyond the remaining time stops even a lone endpoint in round two`() = client(folder) {
        provider.sequence(
            LicenseProvider { LicenseResponse(503) },
            LicenseProvider { LicenseResponse(503, retryAfter = 13.seconds) },
        )
        start().expect(LicenseCode.LK_05)
        assertEquals(2, provider.requests.size)
        assertTrue(scheduler.currentTime in 2400L..3600L)
    }

    @Test
    fun `a deferred host cannot delay a ready peer and is still eligible in the last round`() = client(folder) {
        val product = server.product(endpoints = listOf("https://one.invalid", "https://two.invalid"))
        val times = mutableListOf<Pair<String, Long>>()
        val via = LicenseProvider {
            times += it.endpoint.host to scheduler.currentTime
            when {
                times.size == 1 -> LicenseResponse(503, retryAfter = 13.seconds)
                it.endpoint.host == "two.invalid" -> LicenseResponse(503)
                else -> provider.validate(it)
            }
        }
        start(product = product, via = via).getOrThrow()
        assertEquals(listOf("one.invalid", "two.invalid", "two.invalid"), times.take(3).map { it.first })
        assertTrue(times[2].second in 2400L..3600L)
        assertEquals("one.invalid" to 13000L, times.last())
    }

    @Test
    fun `slow attempts before DNS recovery leave room for a last lookup and its reply`() = client(folder) {
        val product = server.product(endpoints = listOf("https://one.invalid", "https://two.invalid"))
        for (dns in listOf("one.invalid", "two.invalid")) {
            val before = scheduler.currentTime
            val lookups = mutableListOf<Long>()
            val via = LicenseProvider {
                if (it.endpoint.host != dns) awaitCancellation()
                lookups += scheduler.currentTime - before
                if (lookups.last() <= 10000L) throw UnknownHostException()
                delay(900)
                provider.validate(it)
            }
            start(product = product, via = via).getOrThrow().close()
            println("DNS $dns, attempts $lookups, virtual startup ms ${scheduler.currentTime - before}")
            assertTrue(lookups.size in 2..3)
            assertTrue(lookups.last() in 10001L..14000L)
            assertTrue(scheduler.currentTime - before <= 15000L)
            lease.deleteExisting()
        }
    }

    @Test
    fun `two silent requests in round two cannot take the time reserved for DNS`() = client(folder) {
        val product = server.product(endpoints = listOf("https://one.invalid", "https://two.invalid"))
        var requests = 0
        val via = LicenseProvider {
            requests++
            when {
                requests == 1 -> throw UnknownHostException()

                requests <= 4 -> awaitCancellation()

                else -> {
                    assertTrue(scheduler.currentTime in 10001L..13001L)
                    delay(900)
                    provider.validate(it)
                }
            }
        }
        start(product = product, via = via).getOrThrow()
        assertEquals(5, requests)
    }

    @Test
    fun `cached DNS failure and slow second round still leave a final attempt`() = client(folder) {
        val times = mutableListOf<Long>()
        val via = LicenseProvider {
            times += scheduler.currentTime
            when (times.size) {
                1 -> throw UnknownHostException()

                2 -> awaitCancellation()

                else -> {
                    if (scheduler.currentTime <= 10000L) throw UnknownHostException()
                    delay(900)
                    provider.validate(it)
                }
            }
        }
        start(via = via).getOrThrow()
        assertEquals(3, times.size)
        assertTrue(scheduler.currentTime in 10901L..15000L)
    }
}
