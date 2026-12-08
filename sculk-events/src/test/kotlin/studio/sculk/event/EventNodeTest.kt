@file:OptIn(SculkExperimental::class)

package studio.sculk.event

import kotlinx.coroutines.async
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeExecutor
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
