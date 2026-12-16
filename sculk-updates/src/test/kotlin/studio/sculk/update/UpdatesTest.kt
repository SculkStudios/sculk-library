package studio.sculk.update

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.identity.Identity
import net.kyori.adventure.pointer.Pointers
import net.kyori.adventure.text.Component
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.testkit.FakeCommandSource
import studio.sculk.testkit.FakeRuntime
import studio.sculk.testkit.RecordingLog
import studio.sculk.update.testing.FakeUpdateChecker
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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
    fun `the template follows a reload on join and is read only for a new greeting`() {
        var message = "old"
        var reads = 0
        checker.publish("1.1.0", "https://example.invalid")
        val notices = Updates.open(
            runtime.scope,
            { UpdateSettings() },
            checker,
            runtime.log,
            template = {
                reads++
                message
            },
            firstCheckAfter = Duration.ZERO,
        )
        runtime.executor.tickUntil { notices.status != null }
        val admin = FakeCommandSource("Admin", permissions = setOf("example.updates"))
        val joined = player(admin, UUID.randomUUID())
        message = "<plugin> now <latest>"
        notices.greet(joined, FakeCommandSource("Player"))
        repeat(2) { notices.greet(joined, admin) }
        message = "new: <url>"
        notices.greet(player(admin, UUID.randomUUID()), admin)
        assertEquals(listOf("Example now 1.1.0", "new: https://example.invalid"), admin.plainMessages)
        assertEquals(2, reads)
    }

    @Test
    fun `a failed template is read again on the next join and only until the greeting succeeds`() {
        checker.publish("1.1.0")
        var reads = 0
        val notices = Updates.open(
            runtime.scope,
            UpdateSettings(),
            checker,
            runtime.log,
            template = {
                check(++reads > 1) { "Reloading" }
                "Available: <latest>"
            },
            firstCheckAfter = Duration.ZERO,
        )
        runtime.executor.tickUntil { notices.status != null }
        val admin = FakeCommandSource("Admin", permissions = setOf("example.updates"))
        val joined = player(admin, UUID.randomUUID())
        assertThrows(IllegalStateException::class.java) { notices.greet(joined, admin) }
        repeat(2) { notices.greet(joined, admin) }
        assertEquals(2, reads)
        assertEquals(listOf("Available: 1.1.0"), admin.plainMessages)
    }

    @Test
    fun `a failed send lets the next join retry the same version`() {
        checker.publish("1.1.0")
        val notices = Updates.open(runtime.scope, UpdateSettings(), checker, runtime.log, firstCheckAfter = Duration.ZERO)
        runtime.executor.tickUntil { notices.status != null }
        val admin = FakeCommandSource("Admin", permissions = setOf("example.updates"))
        val id = UUID.randomUUID()
        val joined = player(admin, id)
        val disconnected = player(admin, id) { error("Disconnected") }
        assertThrows(IllegalStateException::class.java) { notices.greet(disconnected, admin) }
        repeat(2) { notices.greet(joined, admin) }
        assertEquals(1, admin.messages.size)
    }

    @Test
    fun `overlapping joins share a greeting and an older failure leaves a newer greeting intact`() {
        checker.publish("1.1.0")
        val notices = Updates.open(runtime.scope, UpdateSettings(), checker, runtime.log, firstCheckAfter = Duration.ZERO)
        runtime.executor.tickUntil { notices.status != null }
        val admin = FakeCommandSource("Admin", permissions = setOf("example.updates"))
        val id = UUID.randomUUID()
        val joined = player(admin, id)
        val sending = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val first = player(admin, id) {
            sending.countDown()
            assertTrue(finish.await(5, TimeUnit.SECONDS))
            error("Disconnected")
        }
        val failure = CompletableFuture.runAsync {
            assertThrows(IllegalStateException::class.java) { notices.greet(first, admin) }
        }
        try {
            assertTrue(sending.await(5, TimeUnit.SECONDS))
            notices.greet(joined, admin)
            assertTrue(admin.messages.isEmpty())
            checker.publish("1.2.0")
            runtime.executor.run { checker.check() }
            notices.greet(joined, admin)
            assertEquals(1, admin.messages.size)
        } finally {
            finish.countDown()
            failure.get(5, TimeUnit.SECONDS)
        }
        notices.greet(joined, admin)
        assertEquals(1, admin.messages.size)
        assertTrue(admin.plainMessages.single().startsWith("Example 1.2.0 is available"))
    }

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

    // A player as Paper presents one: an audience that knows its UUID.
    private fun player(source: FakeCommandSource, id: UUID, send: (Component) -> Unit = source.audience::sendMessage): Audience =
        object : Audience {
            override fun pointers(): Pointers = Pointers.builder().withStatic(Identity.UUID, id).build()

            override fun sendMessage(message: Component) {
                send(message)
            }
        }

    @Test
    fun `a player hears about each version once however often they rejoin, and one without a UUID every time`() {
        checker.publish("1.1.0", "https://example.invalid/download")
        val notices = Updates.open(runtime.scope, UpdateSettings(), checker, runtime.log, firstCheckAfter = Duration.ZERO)
        runtime.executor.tickUntil { notices.status != null }
        val admin = FakeCommandSource("Admin", permissions = setOf("example.updates"))
        val joined = player(admin, UUID.randomUUID())

        repeat(3) { notices.greet(joined, admin) }
        assertEquals(1, admin.plainMessages.size)

        checker.publish("1.2.0", "https://example.invalid/download")
        runtime.executor.run { checker.check() }
        notices.greet(joined, admin)
        notices.greet(joined, admin)
        assertEquals(2, admin.plainMessages.size)
        assertTrue(admin.plainMessages.last().startsWith("Example 1.2.0 is available"))

        val console = FakeCommandSource("Console", permissions = setOf("example.updates"))
        repeat(2) { notices.greet(console.audience, console) }
        assertEquals(2, console.plainMessages.size)
        notices.close()
    }

    @Test
    fun `settings read again follow a reload, so an owner can switch checks and join notices off and on`() {
        var current = UpdateSettings(enabled = false)
        checker.publish("1.1.0")
        val notices = Updates.open(runtime.scope, { current }, checker, runtime.log, firstCheckAfter = Duration.ZERO)
        runtime.executor.tick(5)
        assertFalse(notices.enabled)
        assertEquals(0, checker.checks)

        current = UpdateSettings()
        runtime.executor.tickUntil(maxTicks = 2_000) { checker.checks == 1 }
        assertTrue(notices.enabled)
        val admin = FakeCommandSource("Admin", permissions = setOf("example.updates"))

        current = UpdateSettings(notifyOnJoin = false)
        notices.greet(admin.audience, admin)
        assertEquals(emptyList<String>(), admin.plainMessages)

        current = UpdateSettings(enabled = false)
        runtime.executor.tick(2_500)
        assertEquals(1, checker.checks)
        assertFalse(notices.enabled)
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
