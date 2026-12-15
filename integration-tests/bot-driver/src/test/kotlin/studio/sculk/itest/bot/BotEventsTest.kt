package studio.sculk.itest.bot

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BotEventsTest {
    @Test
    fun `only a live quiet client can finish a negative observation`() {
        val events = BotEvents("bot")
        assertFalse(events.sees("ICON", 1))
        events.receive(BotEvent("DISCONNECTED", listOf("lost")))
        val failure = assertThrows(IllegalStateException::class.java) { events.sees("ICON", 100) }
        assertTrue("lost" in failure.message.orEmpty())
        assertThrows(IllegalStateException::class.java) { events.sees("ICON", 1) }
    }

    @Test
    fun `end of output fails an unfinished wait even without a disconnect event`() {
        val events = BotEvents("bot")
        events.end()
        assertThrows(IllegalStateException::class.java) { events.sees("ICON", 100) }
        assertThrows(IllegalStateException::class.java) { events.await("ICON", 1) }
    }

    @Test
    fun `a busy queue cannot extend the thirty second deadline or hide recent events`() {
        for (slot in listOf(false, true)) {
            var time = -100_000_000L
            val events = BotEvents("bot") { time += 100_000_000L; time }
            repeat(400) { tick ->
                events.receive(if (tick == 350) BotEvent("SLOT", listOf("7", "0", "1", "late")) else BotEvent("CHAT", listOf("$tick")))
            }
            val failure = assertThrows(IllegalStateException::class.java) {
                if (slot) events.awaitSlot(1, "late") else events.await("SLOT")
            }
            assertEquals(30_000_000_000L, time)
            assertTrue("CHAT 298" in failure.message.orEmpty(), failure.message)
        }
    }

    @Test
    fun `a silent process exit fails a negative observation`() {
        val events = object : BotEvents("bot") {
            override fun exitFailure(): String = "bot exited"
        }
        assertThrows(IllegalStateException::class.java) { events.sees("ICON", 1) }
    }

    @Test
    fun `a wanted disconnect is delivered before the end of output`() {
        val events = BotEvents("bot")
        events.receive(BotEvent("DISCONNECTED", listOf("kick")))
        events.end()
        assertTrue(events.sees("DISCONNECTED", 100) { it.fields.single() == "kick" })
    }
}
