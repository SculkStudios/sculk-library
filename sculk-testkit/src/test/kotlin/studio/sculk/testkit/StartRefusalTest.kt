@file:OptIn(SculkExperimental::class)

package studio.sculk.testkit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import studio.sculk.runtime.StartRefused
import studio.sculk.runtime.refuseStart
import studio.sculk.runtime.startFailed
import java.io.IOException

class StartRefusalTest {
    private val outcome = "It will be disabled."

    private fun failureOf(block: () -> Unit): Throwable = assertThrows<Throwable> { block() }

    @Test
    fun `a refusal is logged as one line with its reason and hint and no stack trace`() {
        val log = RecordingLog()
        val thrown = failureOf { refuseStart("No licence key is set.", "Put your key in config.yml and restart.") }

        log.startFailed("Votes", outcome, thrown)

        val entry = log.errors.single()
        assertEquals(
            "Votes did not start: No licence key is set. Put your key in config.yml and restart. It will be disabled.",
            entry.message,
        )
        assertNull(entry.cause)
    }

    @Test
    fun `a refusal carries the failure it was given`() {
        val failure = StartRefused("The database is unreachable.")
        val thrown = assertThrows<SculkFailureException> { refuseStart(failure) }
        assertSame(failure, thrown.failure)
    }

    @Test
    fun `a failed result rethrown with getOrThrow logs its sentence with only its own cause`() {
        val log = RecordingLog()
        val io = IOException("connection refused")
        val thrown = failureOf { SculkFailure.OperationFailed("connect to the vote server", io).getOrThrow() }

        log.startFailed("Votes", outcome, thrown)

        val entry = log.errors.single()
        assertEquals("Votes did not start: ${(thrown as SculkFailureException).failure.describe()} It will be disabled.", entry.message)
        assertSame(io, entry.cause)
    }

    @Test
    fun `any other exception is a bug and is logged with its full stack trace`() {
        val log = RecordingLog()
        val bug = IllegalStateException("listener registered twice")

        log.startFailed("Votes", outcome, bug)

        val entry = log.errors.single()
        assertEquals("Votes failed to start. It will be disabled.", entry.message)
        assertSame(bug, entry.cause)
    }
}
