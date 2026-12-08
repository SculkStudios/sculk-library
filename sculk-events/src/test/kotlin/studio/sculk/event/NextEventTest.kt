@file:OptIn(SculkExperimental::class)

package studio.sculk.event

import kotlinx.coroutines.async
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.execution.delayTicks
import studio.sculk.testkit.FakeExecutor
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class NextEventTest {
    private class Chat(val player: String, val text: String) : Cancellable {
        override var isCancelled: Boolean = false
    }

    private val executor = FakeExecutor()
    private val scope = SculkScope.root("plugin", executor) {}
    private val bus = LocalEventBus(scope) { _, failure -> throw AssertionError(failure) }

    @Test
    fun `next returns the first event that passes the filter`() {
        val reply = executor.run {
            val waiting = async { bus.next<Chat>(30.seconds) { it.player == "Steve" } }
            yield()
            bus.fire(Chat("Alex", "not me"))
            bus.fire(Chat("Steve", "yes"))
            bus.fire(Chat("Steve", "too late"))
            waiting.await()
        }
        assertEquals("yes", reply?.text)
    }

    @Test
    fun `next leaves no handler behind once it returns`() {
        executor.run {
            val waiting = async { bus.next<Chat>(30.seconds) }
            yield()
            bus.fire(Chat("Steve", "hi"))
            waiting.await()
        }
        var seen = 0
        bus.listen<Chat> { seen++ }
        executor.run { bus.fire(Chat("Steve", "again")) }
        assertEquals(1, seen, "only the new handler saw the second event")
    }

    @Test
    fun `next returns null when the timeout passes first`() {
        val reply = executor.run { bus.next<Chat>(20.milliseconds) }
        assertNull(reply)
    }

    @Test
    fun `next skips a cancelled event unless asked for cancelled events`() {
        val replies = executor.run {
            val plain = async { bus.next<Chat>(30.seconds) }
            val any = async { bus.next<Chat>(30.seconds, includeCancelled = true) }
            yield()
            bus.fire(Chat("Steve", "blocked").also { it.isCancelled = true })
            bus.fire(Chat("Steve", "allowed"))
            plain.await()?.text to any.await()?.text
        }
        assertEquals("allowed" to "blocked", replies)
    }

    @Test
    fun `next returns null when the events' scope closes while it waits`() {
        val child = scope.child("session")
        val childBus = LocalEventBus(child) { _, failure -> throw AssertionError(failure) }
        val reply = executor.run {
            val waiting = async { childBus.next<Chat>(30.seconds) }
            delayTicks(1)
            child.close()
            waiting.await()
        }
        assertNull(reply)
        assertTrue(child.isClosed)
    }
}
