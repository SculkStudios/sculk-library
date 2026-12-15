@file:OptIn(SculkExperimental::class)

package studio.sculk.placeholder

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.getOrNull
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import studio.sculk.testkit.RecordingLog
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class PlaceholderOutageTest {
    private val clock = FakeClock()
    private val executor = FakeExecutor()
    private val failures = mutableListOf<Throwable>()
    private val scope = SculkScope.root("plugin", executor) { failures += it }
    private val steve = Viewer("Steve")
    private var down = false
    private var loads = 0

    private fun balance(placeholders: PlaceholderRegistry) = placeholders.audienceAsync("shop:balance", Refresh.Live, initial = 0) {
        loads++
        if (down) error("database down") else 100
    }

    /** Renders, lets the load run, and waits out the retry back-off, [times] over. */
    private fun retry(placeholder: AudiencePlaceholder<Int>, times: Int) = repeat(times) {
        placeholder.value(steve)
        executor.tick()
        clock.advance(5.seconds)
    }

    @Test
    fun `a database outage is reported once, not once per retry`() {
        val balance = balance(PlaceholderRegistry(scope, clock))
        down = true
        retry(balance, 10)
        assertEquals(10, loads, "every retry still tries the database")
        assertEquals(1, failures.size, failures.joinToString { it.message.orEmpty() })
    }

    @Test
    fun `with a log, the outage is written there once and its end once`() {
        val log = RecordingLog()
        val balance = balance(PlaceholderRegistry(scope, log, clock))
        down = true
        retry(balance, 6)
        clock.advance(2.minutes)
        down = false
        retry(balance, 3)

        assertEquals(100, balance.value(steve).getOrNull())
        assertTrue(failures.isEmpty(), "nothing reaches the scope's failure handler when a log is given")
        val (warning, back) = log.entries
        assertEquals(2, log.entries.size, log.entries.joinToString { it.message })
        assertEquals(RecordingLog.Level.WARN, warning.level)
        assertTrue(warning.message.startsWith("Placeholder <shop_balance> is unavailable: loading it threw"), warning.message)
        assertEquals("database down", warning.cause?.message)
        assertEquals(RecordingLog.Level.INFO, back.level)
        assertEquals("Placeholder <shop_balance> is available again after 2m 30s down (6 failed attempts).", back.message)
    }

    @Test
    fun `a second outage after a recovery is reported again`() {
        val balance = balance(PlaceholderRegistry(scope, clock))
        down = true
        retry(balance, 2)
        down = false
        retry(balance, 1)
        down = true
        retry(balance, 2)
        assertEquals(2, failures.size)
    }
}
