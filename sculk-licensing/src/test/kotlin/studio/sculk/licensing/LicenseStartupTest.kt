@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package studio.sculk.licensing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.execution.ExecutionContext
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeLicenseServer.Tamper
import studio.sculk.testkit.FakeRuntime
import studio.sculk.testkit.assertClean
import studio.sculk.testkit.leakAudit
import java.net.http.HttpClient
import java.net.http.HttpClient.Version
import java.net.http.HttpHeaders
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.Flow
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

internal class LicenseStartupTest {
    @TempDir
    lateinit var folder: Path

    @Test
    fun `unsigned statuses HTML exceptions and silence allow only an existing lease`() = client(folder) {
        server.unsignedRefusal(403)
        start().expect(LicenseCode.LK_05)
        server.accept()
        open().close()
        val original = lease.readText()
        for ((status, lk) in mapOf(400 to 24, 429 to 22, 502 to 23, 403 to 21, 404 to 21, 409 to 21, 200 to 21)) {
            server.unsignedRefusal(status)
            open().close()
            assertTrue("LK-$lk" in log.last())
        }
        for (status in listOf(200, 403)) {
            for (text in listOf("plain text", "<html>error</html>")) {
                start(via = LicenseProvider { LicenseResponse(status, text.encodeToByteArray()) }).getOrThrow().close()
                assertTrue("LK-21" in log.last())
            }
        }
        start(via = LicenseProvider { error("Host unavailable") }).getOrThrow().close()
        server.hang()
        open().close()
        assertEquals(original, lease.readText())
    }

    @Test
    fun `a verified refusal on any attempt wins over an outage and checks end`() = client(folder) {
        val product = server.product(checksEnd = clock.now())
        server.failWith(503)
        start(product = product).getOrThrow().close()
        assertTrue(log.last().contains("period"))
        server.accept()
        open().close()
        provider.sequence(LicenseProvider { LicenseResponse(503) })
        server.refuse("key_revoked", "LK-12")
        start(product = product).expect(LicenseCode.LK_12)
        assertFalse(lease.exists())
        server.failWith(503)
        start(product = product).expect(LicenseCode.LK_12)
    }

    @Test
    fun `tamper replay and lifetime caps never issue a verdict and revocations persist`() = client(folder) {
        val actual = SculkLicensingProvider(server)
        lateinit var saved: LicenseResponse
        start(via = LicenseProvider { actual.validate(it).also { reply -> saved = reply } }).getOrThrow().close()
        start(via = LicenseProvider { saved }).getOrThrow().close()
        assertTrue("LK-34" in log.last())
        for (change in Tamper.entries - Tamper.RevokedKid) {
            server.tamper(change)
            open().close()
            val lk = when (change) {
                Tamper.BadSignature, Tamper.EditedPayload -> "LK-33"
                Tamper.UnknownRoot -> "LK-31"
                else -> "LK-34"
            }
            assertTrue(lk in log.last(), change.name)
        }
        server.accept(169)
        open().close()
        assertTrue("LK-38" in log.last())
        server.accept(renewHours = 25)
        open().close()
        assertTrue("LK-38" in log.last())
        server.tamper(Tamper.RevokedKid)
        val revoked = start() as LicenseFailure
        assertTrue("LK-32" in revoked.hint.orEmpty())
        assertTrue(state.readText().contains(server.kid))
        server.accept()
        start().expect(LicenseCode.LK_08)
        state.deleteExisting()
        start(product = server.product(revokedKids = setOf(server.kid))).expect(LicenseCode.LK_08)
    }

    @Test
    fun `revocation inputs are immutable snapshots and verifier failure is untrusted`() = client(folder) {
        val compiled = mutableSetOf("test-old")
        val product = server.product(revokedKids = compiled)
        val observed = mutableSetOf("test-new")
        val context = product.context(observed, 0)
        compiled.clear()
        observed.clear()
        assertEquals(setOf("test-old", "test-new"), context.revokedKids)
        assertEquals(setOf("test-old"), product.context(emptySet(), 0).revokedKids)
        assertThrows(UnsupportedOperationException::class.java) { (context.revokedKids as MutableSet<*>).clear() }
        val store = LeaseStore(folder)
        val exchange = LicenseExchange(
            product,
            store,
            clock,
            newId(),
            sources.resolve().getOrThrow(),
            "1",
            null,
            provider,
        ) { _, _, _, _, _ -> throw IllegalStateException() }
        assertEquals("LK-30", (exchange.ask(false).response as Response.Untrusted).lk)
    }

    @Test
    fun `cancellation while opening releases the request and the child scope`() = client(folder) {
        var cancelled = false
        val job = CoroutineScope(currentCoroutineContext()).launch {
            start(
                via = LicenseProvider {
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled = true
                    }
                },
            )
        }
        scheduler.runCurrent()
        job.cancelAndJoin()
        scheduler.runCurrent()
        assertTrue(cancelled)
        assertFalse(lease.exists())
    }

    @Test
    fun `all endpoints and a trickling body share one deadline`() = client(folder) {
        val product = server.product(endpoints = listOf("https://one.invalid", "https://two.invalid"))
        var cancelled = false
        provider.sequence(
            LicenseProvider {
                delay(4.seconds)
                LicenseResponse(503)
            },
            LicenseProvider {
                try {
                    repeat(20) { delay(1.seconds) }
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            },
        )
        server.hang()
        start(product = product).expect(LicenseCode.LK_05)
        assertTrue(cancelled)
        assertEquals(15000L, scheduler.currentTime)
        assertEquals(listOf("one.invalid", "two.invalid", "one.invalid", "two.invalid"), provider.requests.map { it.endpoint.host })
    }

    @Test
    fun `https only never redirects and streaming cancels at byte 16385`() = client(folder) {
        assertThrows(IllegalArgumentException::class.java) { server.product(endpoints = listOf("http://invalid")) }
        JdkTransport.client().use { assertEquals(HttpClient.Redirect.NEVER, it.followRedirects()) }
        val status = AtomicReference<Int?>()
        val subscriber = JdkTransport.handler(status).apply(object : HttpResponse.ResponseInfo {
            override fun statusCode() = 200
            override fun headers(): HttpHeaders = HttpHeaders.of(emptyMap()) { _, _ -> true }
            override fun version() = Version.HTTP_2
        })
        var cancelled = false
        subscriber.onSubscribe(object : Flow.Subscription {
            override fun request(n: Long) = Unit
            override fun cancel() {
                cancelled = true
            }
        })
        subscriber.onNext(listOf(ByteBuffer.allocate(16384)))
        assertFalse(cancelled)
        subscriber.onNext(listOf(ByteBuffer.allocate(1)))
        assertTrue(cancelled && subscriber.body.toCompletableFuture().isCompletedExceptionally)
        assertEquals(200, status.get())
        assertEquals(1.hours, JdkTransport.retryAfter("7200", Instant.EPOCH))
        assertEquals(1.seconds, JdkTransport.retryAfter("Thu, 1 Jan 1970 00:00:01 GMT", Instant.EPOCH))
    }

    @Test
    fun `public open dispatches source network and manual work off the server context`() {
        val runtime = FakeRuntime().also { it.start() }
        val audit = runtime.leakAudit()
        val server = studio.sculk.testkit.FakeLicenseServer()
        val contexts = mutableListOf<Boolean>()
        val source = KeySource(
            listOf(
                KeyReader(LicenseSource.FILE) {
                    contexts += runtime.executor.owns(ExecutionContext.Async)
                    fixtureKey()
                },
            ),
        )
        val provider = LicenseProvider {
            contexts += runtime.executor.owns(ExecutionContext.Async)
            SculkLicensingProvider(server).validate(it)
        }
        runtime.executor.run {
            val handle = Licensing.open(runtime.scope, server.product(), source, folder, "1", runtime.logged, provider).getOrThrow()
            handle.recheck().getOrThrow()
            handle.close()
        }
        assertEquals(listOf(true, true, true), contexts)
        audit.assertClean()
        runtime.assertClean()
    }
}
