@file:OptIn(SculkExperimental::class)

package studio.sculk.paper

import kotlinx.coroutines.runBlocking
import org.bukkit.event.Cancellable
import org.bukkit.event.Event
import org.bukkit.event.HandlerList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.EventPriority
import studio.sculk.event.LocalEventBus
import studio.sculk.event.listen
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeExecutor

class LocalBukkitEventsTest {
    private val failures = mutableListOf<Throwable>()
    private val scope = SculkScope.root("plugin", FakeExecutor()) { failures += it }
    private val events = LocalEventBus(scope) { _, failure -> failures += failure }

    /** A plugin's own Bukkit event, cancellable as Paper's events are. */
    private class Payout(val amount: Int) :
        Event(),
        Cancellable {
        private var cancelled = false

        override fun isCancelled(): Boolean = cancelled

        override fun setCancelled(cancel: Boolean) {
            cancelled = cancel
        }

        override fun getHandlers(): HandlerList = HANDLERS

        companion object {
            val HANDLERS = HandlerList()
        }
    }

    @Test
    fun `a Bukkit event a handler cancelled reads as cancelled, as it does on Paper`() {
        events.listen<Payout> { it.isCancelled = it.amount > 100 }

        assertFalse(runBlocking { events.call(Payout(1_000)) })
        assertTrue(runBlocking { events.call(Payout(10)) })
        assertEquals(emptyList<Throwable>(), failures)
    }

    @Test
    fun `handlers that leave out cancelled events skip a cancelled Bukkit event`() {
        val seen = mutableListOf<String>()
        events.listen<Payout>(EventPriority.LOW) { it.isCancelled = true }
        events.listen<Payout> { seen += "skipped" }
        events.listen<Payout>(includeCancelled = true) { seen += "included" }

        runBlocking { events.call(Payout(1)) }

        assertEquals(listOf("included"), seen)
    }
}
