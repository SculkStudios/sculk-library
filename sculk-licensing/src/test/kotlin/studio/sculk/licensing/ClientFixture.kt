@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package studio.sculk.licensing

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import studio.sculk.SculkResult
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeLicenseProvider
import studio.sculk.testkit.FakeLicenseServer
import studio.sculk.testkit.FakeRuntime
import studio.sculk.testkit.assertClean
import studio.sculk.testkit.leakAudit
import studio.sculk.time.SculkClock
import java.nio.file.Path
import kotlin.time.Duration

internal fun fixtureKey(index: Int = 0): String = vector("key-format.json").getValue("cases").jsonArray[index].jsonObject.text("input")

internal fun SculkResult<*>.expect(code: LicenseCode) = assertEquals(code, (this as LicenseFailure).code)

internal fun client(folder: Path, test: suspend ClientFixture.() -> Unit) = runTest {
    val fixture = ClientFixture(folder, testScheduler)
    try {
        fixture.test()
    } finally {
        fixture.close()
    }
}

internal class ClientFixture(val folder: Path, val scheduler: TestCoroutineScheduler) {
    val clock = FakeClock()

    // Request delays advance the deadline even when the server's wall clock is fixed.
    private val timing = object : SculkClock by clock {
        override fun monotonicNanos(): Long = scheduler.currentTime * 1_000_000
    }
    val runtime = FakeRuntime(clock = clock).also { it.start() }
    private val audit = runtime.leakAudit()
    private val dispatcher = StandardTestDispatcher(scheduler)
    val server = FakeLicenseServer(clock)
    val provider = FakeLicenseProvider(SculkLicensingProvider(server))
    val sources = KeySources.embedded(fixtureKey())
    val install = folder.resolve("license.install")
    val state = folder.resolve("license.state")
    val lease = folder.resolve("license.lease")
    val log get() = runtime.logged.entries.map { it.message }
    private val handles = mutableListOf<License>()

    suspend fun start(
        keys: KeySource = sources,
        product: LicenseProduct = server.product(),
        store: LeaseStore = LeaseStore(folder),
        via: LicenseProvider = provider,
        runtimeCheck: () -> SculkResult<Unit> = Ed25519::checkRuntime,
    ): SculkResult<License> {
        val result = Licensing.start(
            runtime.scope, product, keys, store, "1.2.3", runtime.logged, via, timing, runtime.platform, dispatcher, runtimeCheck,
        )
        if (result is SculkResult.Success) handles.add(result.value)
        return result
    }

    suspend fun open(): License = start().getOrThrow()

    fun advance(duration: Duration) {
        clock.advance(duration)
        scheduler.advanceTimeBy(duration.inWholeMilliseconds)
        scheduler.runCurrent()
    }

    fun close() {
        handles.forEach(License::close)
        scheduler.runCurrent()
        audit.assertClean()
        runtime.assertClean()
    }
}
