@file:OptIn(SculkExperimental::class)

package studio.sculk.execution

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkFailureException
import studio.sculk.annotation.SculkExperimental
import studio.sculk.testkit.FakeExecutor
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.measureTime

class ScopeCloseTest {
    private val executor = FakeExecutor()
    private val failures = CopyOnWriteArrayList<Throwable>()
    private val scope = SculkScope.root("plugin", executor) { failures += it }
    private val events = CopyOnWriteArrayList<String>()

    /** A database stand-in that refuses writes once closed, as a closed pool does. */
    private inner class Store(private val name: String) : AutoCloseable {
        @Volatile
        var closed = false
            private set

        suspend fun write(row: String) {
            withAsync {
                delayTicks(3)
                check(!closed) { "$name is closed; '$row' was lost." }
                events += row
            }
        }

        override fun close() {
            closed = true
            events += "$name closed"
        }
    }

    private fun failuresOf(): List<SculkFailure> = failures.map { (it as SculkFailureException).failure }

    @Test
    fun `a finally block that writes through the database lands before the database closes`() {
        val database = scope.resources.own(Store("database"))
        scope.onClose { database.write("cache flushed") }
        scope.launch {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { database.write("countdown saved") }
            }
        }
        executor.tick()
        scope.close()
        assertEquals(listOf("countdown saved", "cache flushed", "database closed"), events)
        assertTrue(failures.isEmpty(), "$failures")
    }

    @Test
    fun `close actions run off every game thread`() {
        var async = false
        scope.onClose { async = executor.owns(ExecutionContext.Async) }
        scope.close()
        assertTrue(async)
    }

    @Test
    fun `a hung close action is cancelled when its timeout passes and is reported`() {
        val database = scope.resources.own(Store("database"))
        var cancelled = false
        scope.onClose(timeout = 200.milliseconds) {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        }
        val took = TimeSource.Monotonic.measureTime { scope.close() }
        assertTrue(database.closed)
        assertTrue(took < 5.seconds, "close took $took")
        executor.tickUntil { cancelled }
        val timeout = assertInstanceOf(SculkFailure.Timeout::class.java, failuresOf().single())
        assertEquals("A close action of scope 'plugin'", timeout.operation)
        assertEquals(200.milliseconds, timeout.limit)
    }

    @Test
    fun `a coroutine that never finishes unwinding is reported and the resources close after the wait`() {
        val database = scope.resources.own(Store("database"))
        scope.onClose(timeout = 200.milliseconds) { events += "close action" }
        scope.launch {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { suspendCancellableCoroutine<Unit> { } }
            }
        }
        executor.tick()
        scope.close()
        assertTrue(database.closed)
        assertEquals(listOf("close action", "database closed"), events)
        val timeout = assertInstanceOf(SculkFailure.Timeout::class.java, failuresOf().single())
        assertEquals("Unwinding the coroutines of scope 'plugin'", timeout.operation)
    }

    @Test
    fun `a close action that throws is reported and the next one still runs`() {
        scope.onClose { events += "first registered" }
        scope.onClose { error("flush failed") }
        scope.close()
        assertEquals(listOf("first registered"), events)
        val failed = assertInstanceOf(SculkFailure.OperationFailed::class.java, failuresOf().single())
        assertEquals("flush failed", failed.cause.message)
    }

    @Test
    fun `closing a child returns at once and its resources close in Async after its close actions`() {
        val session = scope.child("player")
        val stats = session.resources.own(Store("stats"))
        var closedOn: Boolean? = null
        session.resources.onClose { closedOn = executor.owns(ExecutionContext.Async) }
        session.onClose { stats.write("final stats row") }
        session.close()
        session.close()
        assertTrue(session.isClosed)
        assertFalse(stats.closed)
        assertThrows<IllegalStateException> { session.launch { } }
        executor.tickUntil { stats.closed }
        assertEquals(listOf("final stats row", "stats closed"), events)
        assertEquals(true, closedOn)
    }

    @Test
    fun `the root waits for a child that is still running its close actions`() {
        val database = scope.resources.own(Store("database"))
        val session = scope.child("player")
        session.onClose { database.write("final stats row") }
        session.close()
        scope.close()
        assertEquals(listOf("final stats row", "database closed"), events)
        assertTrue(failures.isEmpty(), "$failures")
    }

    @Test
    fun `close actions of children run before their parent's, and a scope's newest first`() {
        scope.onClose { events += "plugin, first" }
        scope.onClose { events += "plugin, second" }
        scope.child("player").onClose { events += "player" }
        scope.close()
        assertEquals(listOf("player", "plugin, second", "plugin, first"), events)
    }

    @Test
    fun `a closed registration does not run`() {
        scope.onClose { events += "kept" }
        scope.onClose { events += "cancelled" }.close()
        scope.close()
        assertEquals(listOf("kept"), events)
    }

    @Test
    fun `a scope without close actions still closes at once without waiting for its coroutines`() {
        val database = scope.resources.own(Store("database"))
        scope.launch {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { database.write("too late") }
            }
        }
        executor.tick()
        scope.close()
        assertTrue(database.closed)
        assertEquals(listOf("database closed"), events)
    }

    @Test
    fun `a timeout outside the allowed range is refused, as is a close action on a closed scope`() {
        assertThrows<IllegalArgumentException> { scope.onClose(Duration.ZERO) { } }
        assertThrows<IllegalArgumentException> { scope.onClose(SculkScope.MAX_CLOSE_TIMEOUT + 1.milliseconds) { } }
        val session = scope.child("player")
        scope.close()
        assertThrows<IllegalStateException> { scope.onClose { } }
        assertThrows<IllegalStateException> { session.onClose { } }
    }

    @Test
    fun `a save cut off by its own time limit is reported, and the others still run`() {
        scope.onClose { events += "saved" }
        scope.onClose { withTimeout(50.milliseconds) { awaitCancellation() } }
        scope.close()
        assertEquals(listOf("saved"), events)
        val failed = assertInstanceOf(SculkFailure.OperationFailed::class.java, failuresOf().single())
        assertEquals("run a close action of scope 'plugin'", failed.operation)
    }

    @Test
    fun `everything below a scope that is closing is closed to new work while its saves still run`() {
        val round = scope.child("round")
        val session = round.child("session")
        val saved = CompletableDeferred<Unit>()
        round.onClose { saved.await() }
        round.close()
        executor.tick(3)
        assertTrue(session.isClosed)
        assertFalse(scope.isClosed)
        assertThrows<IllegalStateException> { session.child("menu") }
        assertThrows<IllegalStateException> { session.launch { } }
        assertThrows<IllegalStateException> { session.async { } }
        assertThrows<IllegalStateException> { session.onClose { } }
        saved.complete(Unit)
        executor.tick(3)
        assertTrue(session.resources.isClosed)
    }

    @Test
    fun `an undispatched start in a scope that closes just before it runs none of the coroutine`() {
        val session = scope.child("session")
        var ran = false
        // Closes the scope as the new coroutine's context is put together, after launch found the scope open.
        val closing = object : AbstractCoroutineContextElement(ClosingScope) {
            override fun <R> fold(initial: R, operation: (R, CoroutineContext.Element) -> R): R {
                session.close()
                return super.fold(initial, operation)
            }
        }
        val job = session.launch(closing, CoroutineStart.UNDISPATCHED) { ran = true }
        assertTrue(job.isCancelled)
        assertFalse(ran)
        assertTrue(failures.isEmpty(), "$failures")
    }

    private object ClosingScope : CoroutineContext.Key<CoroutineContext.Element>
}
