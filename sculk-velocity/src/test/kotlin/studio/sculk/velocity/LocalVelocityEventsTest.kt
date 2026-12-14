@file:OptIn(SculkExperimental::class)

package studio.sculk.velocity

import com.velocitypowered.api.event.ResultedEvent
import com.velocitypowered.api.event.ResultedEvent.GenericResult
import kotlinx.coroutines.runBlocking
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

class LocalVelocityEventsTest {
    private val failures = mutableListOf<Throwable>()
    private val scope = SculkScope.root("plugin", FakeExecutor(FakeExecutor.ThreadModel.PROXY)) { failures += it }
    private val events = LocalEventBus(scope) { _, failure -> failures += failure }

    /** A plugin's own Velocity event, decided by its result as the proxy's events are. */
    private class Transfer(val server: String, private var result: GenericResult? = GenericResult.allowed()) :
        ResultedEvent<GenericResult> {
        override fun getResult(): GenericResult? = result

        override fun setResult(result: GenericResult?) {
            this.result = result
        }
    }

    @Test
    fun `a Velocity event a handler denied reads as cancelled, as it does on Velocity`() {
        events.listen<Transfer> { if (it.server == "closed") it.setResult(GenericResult.denied()) }

        assertFalse(runBlocking { events.call(Transfer("closed")) })
        assertTrue(runBlocking { events.call(Transfer("lobby")) })
        assertEquals(emptyList<Throwable>(), failures)
    }

    @Test
    fun `a Velocity event without a result is not cancelled`() {
        assertTrue(runBlocking { events.call(Transfer("lobby", result = null)) })
    }

    @Test
    fun `handlers that leave out cancelled events skip a denied Velocity event`() {
        val seen = mutableListOf<String>()
        events.listen<Transfer>(EventPriority.LOW) { it.setResult(GenericResult.denied()) }
        events.listen<Transfer> { seen += "skipped" }
        events.listen<Transfer>(includeCancelled = true) { seen += "included" }

        runBlocking { events.call(Transfer("lobby")) }

        assertEquals(listOf("included"), seen)
    }
}
