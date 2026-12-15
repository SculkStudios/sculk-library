package studio.sculk.update

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.testkit.FakeCommandSource
import studio.sculk.testkit.FakeRuntime
import studio.sculk.testkit.RecordingLog
import studio.sculk.update.testing.FakeUpdateChecker
import kotlin.time.Duration

class UpdatesTest {
    private val runtime = FakeRuntime(name = "Example").apply { start() }
    private val checker = FakeUpdateChecker("1.0.0")

    @AfterEach
    fun close() {
        runtime.close()
    }

    private fun infos() = runtime.logged.entries.filter { it.level == RecordingLog.Level.INFO }.map { it.message }

    @Test
    fun `an available update is logged once to the console, off the server thread`() {
        checker.publish("1.1.0", "https://example.invalid/download")
        val notices = Updates.open(runtime.scope, UpdateSettings(), checker, runtime.log, firstCheckAfter = Duration.ZERO)
        runtime.executor.tickUntil { checker.checks > 0 && infos().isNotEmpty() }
        assertTrue(notices.enabled)
        assertEquals(listOf("Example 1.1.0 is available; this server runs 1.0.0: https://example.invalid/download"), infos())
        notices.close()
    }

    @Test
    fun `a permitted player hears about an update on join and others do not`() {
        checker.publish("1.1.0", "https://example.invalid/download")
        val notices = Updates.open(runtime.scope, UpdateSettings(), checker, runtime.log, firstCheckAfter = Duration.ZERO)
        runtime.executor.tickUntil { notices.status != null }
        val admin = FakeCommandSource("Admin", permissions = setOf("example.updates"))
        val player = FakeCommandSource("Player")
        notices.greet(admin.audience, admin)
        notices.greet(player.audience, player)
        assertEquals(listOf("Example 1.1.0 is available; this server runs 1.0.0. https://example.invalid/download"), admin.plainMessages)
        assertEquals(emptyList<String>(), player.plainMessages)
        notices.close()
    }

    @Test
    fun `nobody hears anything while the server is up to date`() {
        val notices = Updates.open(runtime.scope, UpdateSettings(), checker, runtime.log, firstCheckAfter = Duration.ZERO)
        runtime.executor.tickUntil { notices.status != null }
        val admin = FakeCommandSource("Admin", permissions = setOf("example.updates"))
        notices.greet(admin.audience, admin)
        assertEquals(emptyList<String>(), admin.plainMessages)
        assertEquals(emptyList<String>(), infos())
        notices.close()
    }

    @Test
    fun `an owner who switches checks off gets no request and no notice`() {
        checker.publish("1.1.0")
        val notices = Updates.open(runtime.scope, UpdateSettings(enabled = false), checker, runtime.log, firstCheckAfter = Duration.ZERO)
        runtime.executor.tick(5)
        assertFalse(notices.enabled)
        assertEquals(0, checker.checks)
        val admin = FakeCommandSource("Admin", permissions = setOf("example.updates"))
        notices.greet(admin.audience, admin)
        assertEquals(emptyList<String>(), admin.plainMessages)
    }

    @Test
    fun `the notices say why the last check failed`() {
        checker.answer = UpdateCheckFailed("example.invalid", "HTTP 503")
        val notices = Updates.open(runtime.scope, UpdateSettings(), checker, runtime.log, firstCheckAfter = Duration.ZERO)
        runtime.executor.tickUntil { notices.lastFailure != null }
        assertEquals("Could not check example.invalid for updates: HTTP 503.", notices.lastFailure?.message)
        assertEquals(null, notices.status)
        notices.close()
    }

    @Test
    fun `the JVM flag switches every plugin's checks off`() {
        System.setProperty(Updates.DISABLE_PROPERTY, "false")
        try {
            assertFalse(Updates.open(runtime.scope, UpdateSettings(), checker, runtime.log, firstCheckAfter = Duration.ZERO).enabled)
        } finally {
            System.clearProperty(Updates.DISABLE_PROPERTY)
        }
    }
}
