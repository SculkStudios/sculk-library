@file:OptIn(SculkExperimental::class)

package studio.sculk.testkit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.runtime.Outage
import java.io.IOException
import kotlin.time.Duration.Companion.seconds

class OutageTest {
    private val clock = FakeClock()
    private val recorded = RecordingLog()
    private val database = Outage(recorded, "The vote database", clock)

    @Test
    fun `an outage logs when it goes down and when it comes back, and nothing between`() {
        val cause = IOException("connection refused")
        assertFalse(database.recovered(), "a success while up is silent")
        assertTrue(database.failed("Could not connect", cause))
        clock.advance(30.seconds)
        assertFalse(database.failed("Could not connect", cause))
        assertFalse(database.failed("Could not connect", cause))
        assertTrue(database.isDown)
        assertEquals(3, database.failedAttempts)
        clock.advance(90.seconds)
        assertTrue(database.recovered())
        assertFalse(database.recovered())

        assertEquals(
            listOf(
                RecordingLog.Entry(
                    RecordingLog.Level.WARN,
                    "The vote database is unavailable: Could not connect. Further failures are not logged until it is back.",
                    cause,
                ),
                RecordingLog.Entry(
                    RecordingLog.Level.INFO,
                    "The vote database is available again after 2m down (3 failed attempts).",
                    null,
                ),
            ),
            recorded.entries,
        )
        assertFalse(database.isDown)
        assertEquals(0, database.failedAttempts)
    }

    @Test
    fun `a second outage is logged again`() {
        database.failed(SculkFailure.Timeout("Reading votes", 5.seconds))
        database.recovered()
        database.failed("Still broken.")
        assertEquals(3, recorded.entries.size)
        assertEquals(
            "The vote database is unavailable: Still broken. Further failures are not logged until it is back.",
            recorded.entries.last().message,
        )
    }

    @Test
    fun `a failure reported as a SculkFailure keeps its description and cause`() {
        val cause = IOException("reset")
        database.failed(SculkFailure.OperationFailed("Reading votes", cause))
        val entry = recorded.entries.single()
        assertTrue(entry.message.startsWith("The vote database is unavailable: "), entry.message)
        assertEquals(cause, entry.cause)
    }
}
