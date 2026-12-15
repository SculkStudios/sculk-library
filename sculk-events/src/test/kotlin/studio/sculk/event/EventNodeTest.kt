@file:OptIn(SculkExperimental::class)

package studio.sculk.event

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.execution.delayTicks
import studio.sculk.execution.withAsync
import studio.sculk.testkit.FakeExecutor
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.seconds

class EventNodeTest {
    private class Move(val player: String)

    private val executor = FakeExecutor()
    private val scope = SculkScope.root("plugin", executor) {}
    private val bus = LocalEventBus(scope) { _, failure -> throw AssertionError(failure) }

    private fun fire(vararg events: Move) = executor.run { events.forEach { bus.fire(it) } }

    @Test
    fun `a node passes only the events it accepts`() {
        val session = scope.child("player/Steve")
        val seen = mutableListOf<String>()
        bus.node(session) { (it as? Move)?.player == "Steve" }.listen<Move> { seen += it.player }
        fire(Move("Alex"), Move("Steve"))
        assertEquals(listOf("Steve"), seen)
    }

    @Test
    fun `closing the node's scope unregisters its handlers`() {
        val session = scope.child("player/Steve")
        val seen = mutableListOf<String>()
        val node = bus.node(session)
        node.listen<Move> { seen += "listen ${it.player}" }
        node.observe<Move> { seen += "observe ${it.player}" }
        session.close()
        fire(Move("Steve"))
        executor.tick(2)
        assertEquals(emptyList<String>(), seen)
    }

    @Test
    fun `closing the node's scope ends its observers that are waiting, and leaves the parent's running`() {
        val session = scope.child("player/Steve")
        val gate = CompletableDeferred<Unit>()
        val seen = mutableListOf<String>()
        bus.node(session).observe<Move> {
            try {
                gate.await()
                seen += "session after the wait"
            } finally {
                seen += "session unwound"
            }
        }
        bus.observe<Move> {
            gate.await()
            seen += "parent after the wait"
        }
        fire(Move("Steve"))
        executor.tick(2)
        session.close()
        executor.tick(2)
        assertEquals(listOf("session unwound"), seen)
        gate.complete(Unit)
        executor.tick(2)
        assertEquals(listOf("session unwound", "parent after the wait"), seen)
    }

    @Test
    fun `closing the parent's scope ends a node's observer even when the node belongs to another scope`() {
        val round = SculkScope.root("round", executor) {}
        var unwound = false
        bus.node(round).observe<Move> {
            try {
                awaitCancellation()
            } finally {
                unwound = true
            }
        }
        fire(Move("Steve"))
        executor.tick(2)
        scope.close()
        executor.tick(2)
        assertTrue(unwound)
    }

    @Test
    fun `an observer still queued when the node's scope closes never starts`() {
        val queue = ArrayDeque<Runnable>()
        val later = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                queue += block
            }
        }
        val session = scope.child("player/Steve")
        val seen = mutableListOf<String>()
        bus.node(session).observe<Move> { seen += "session" }
        bus.observe<Move> { seen += "parent" }
        scope.launch(later) {
            bus.fire(Move("Steve"))
            session.close()
        }
        while (queue.isNotEmpty()) queue.removeFirst().run()
        assertEquals(listOf("parent"), seen)
    }

    @Test
    fun `a node's observer runs in the event's own context and its failure is reported with the event`() {
        val failures = mutableListOf<String?>()
        val bus = LocalEventBus(scope) { _, failure -> failures += failure.message }
        var async = false
        bus.node(scope.child("player/Steve")).observe<Move> {
            async = executor.owns(ExecutionContext.Async)
            delayTicks(1)
            error("after ${executor.owns(ExecutionContext.Async)}")
        }
        executor.run { withAsync { bus.fire(Move("Steve")) } }
        executor.tick(3)
        assertTrue(async)
        assertEquals(listOf<String?>("after true"), failures)
    }

    @Test
    fun `registering on a node whose scope has closed is refused`() {
        val session = scope.child("player/Steve")
        val node = bus.node(session)
        session.close()
        assertThrows<IllegalStateException> { node.listen<Move> {} }
        var seen = false
        bus.listen<Move> { seen = true }
        fire(Move("Steve"))
        assertEquals(true, seen, "the parent still works")
    }

    @Test
    fun `a wait on a node ends when the node's scope closes`() {
        val session = scope.child("round")
        val node = bus.node(session)
        val reply = executor.run {
            val waiting = async { node.next<Move>(30.seconds) }
            yield()
            session.close()
            waiting.await()
        }
        assertNull(reply)
    }
}
