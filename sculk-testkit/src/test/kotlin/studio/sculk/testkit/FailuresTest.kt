@file:OptIn(SculkExperimental::class)

package studio.sculk.testkit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.Secret
import studio.sculk.annotation.SculkExperimental
import studio.sculk.failure.FailureSettings
import studio.sculk.failure.FailureSink
import studio.sculk.failure.Failures
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class FailuresTest {
    private val clock = FakeClock()
    private val runtime = FakeRuntime(clock = clock).also { it.start() }
    private val sink = RecordingFailureSink()

    private fun open(settings: FailureSettings = FailureSettings(), vararg sinks: FailureSink = arrayOf(sink)) =
        Failures.open(runtime.scope, settings, sinks.toList(), clock)

    private fun failure(message: String, cause: Throwable? = null) = SculkFailure.OperationFailed(message, cause ?: IOException("down"))

    @Test
    fun `a longer known credential and a userless connection string leave no suffix in a failure`() {
        val failures = open(FailureSettings(secrets = listOf(Secret("hunter2"), Secret("hunter2 & more"))))
        failures.report(failure("hunter2 & more redis://:userless@db"))
        runtime.executor.tick(3)
        val text = sink.reports.single().text
        assertTrue("<redacted> redis://<redacted>@db" in text, text)
    }

    @Test
    fun `the same failure is reported once per window with the count of those held back`() {
        val failures = open(FailureSettings(dedupWindow = 1.minutes))
        repeat(5) { failures.report(failure("reach the database")) }
        clock.advance(61.seconds)
        failures.report(failure("reach the database"))
        runtime.executor.tick(3)
        assertEquals(listOf(0, 4), sink.reports.map { it.repeats })
    }

    @Test
    fun `different failures are not held back as duplicates`() {
        val failures = open()
        failures.report(failure("reach the database"))
        failures.report(failure("reach the web server"))
        runtime.executor.tick(3)
        assertEquals(2, sink.reports.size)
    }

    @Test
    fun `past the rate limit reports are dropped and the next one says how many`() {
        val failures = open(FailureSettings(perMinute = 2))
        repeat(5) { failures.report(failure("job $it")) }
        clock.advance(61.seconds)
        failures.report(failure("job after"))
        runtime.executor.tick(3)
        assertEquals(listOf(0, 0, 3), sink.reports.map { it.dropped })
    }

    @Test
    fun `secrets and credential-shaped values never reach a sink`() {
        val password = Secret("hunter2-database-password")
        val failures = open(FailureSettings(secrets = listOf(password)))
        val cause = IOException(
            "login failed for jdbc:mysql://admin:hunter2-database-password@db/shop?password=other token=abc123 " +
                "https://discord.com/api/webhooks/123/secret-part Bearer eyJhbGciOi",
        )
        failures.report(failure("connect", cause))
        runtime.executor.tick(3)
        val text = sink.reports.single().text
        listOf("hunter2", "other", "abc123", "secret-part", "eyJhbGciOi", "admin:").forEach { leaked ->
            assertFalse(leaked in text, "'$leaked' leaked into: $text")
        }
        assertTrue("password=<redacted>" in text && "token=<redacted>" in text, "the setting names stay: $text")
    }

    @Test
    fun `a sink that throws loses only its own copy`() {
        val failures = open(FailureSettings(), FailureSink { throw IOException("webhook down") }, sink)
        failures.report(failure("save"))
        runtime.executor.tick(3)
        assertEquals(1, sink.reports.size)
        assertEquals(1, failures.failedWrites)
    }

    @Test
    fun `the file sink appends reports and keeps one rotated file`(@TempDir dir: Path) {
        val file = dir.resolve("logs/failures.log")
        val failures = open(FailureSettings(), FailureSink.file(file, maxBytes = 200))
        repeat(4) { failures.report(failure("write chunk $it")) }
        runtime.executor.tick(5)
        assertTrue(Files.exists(file) && Files.exists(dir.resolve("logs/failures.log.1")))
        assertTrue("write chunk 3" in Files.readString(file))
    }

    @Test
    fun `facts travel with every report`() {
        val failures = open(FailureSettings(facts = mapOf("Plugin" to "Shop 2.1")))
        failures.report(failure("save"))
        runtime.executor.tick(3)
        assertTrue("Plugin: Shop 2.1" in sink.reports.single().describe())
    }

    @Test
    fun `closing the scope stops delivery and leaves nothing running`() {
        open()
        runtime.assertClean()
    }
}
