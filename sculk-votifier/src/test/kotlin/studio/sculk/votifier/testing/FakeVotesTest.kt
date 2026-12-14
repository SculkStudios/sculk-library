package studio.sculk.votifier.testing

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import studio.sculk.votifier.Vote
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class FakeVotesTest {
    private val executor = FakeExecutor()
    private val failures = CopyOnWriteArrayList<Throwable>()
    private val scope = SculkScope.root("plugin", executor) { failures += it }
    private val clock = FakeClock(Instant.parse("2026-12-14T12:00:00Z"))
    private val votes = FakeVotes(scope, clock = clock)
    private val steve = UUID.fromString("00000000-0000-0000-0000-000000000001")

    @Test
    fun `a fired vote reaches a listener on the calling thread before fire returns`() {
        val heard = mutableListOf<Vote>()
        votes.listen { heard += it }

        val vote = votes.fire("Steve", service = "PlanetMinecraft.com", uniqueId = steve)

        assertEquals(listOf(vote), heard)
        assertEquals("PlanetMinecraft.com", vote.service)
        assertEquals(steve, vote.uniqueId)
        assertEquals(clock.now(), vote.receivedAt)
        assertEquals(clock.now().toEpochMilli().toString(), vote.timestamp)
        assertEquals(listOf(vote), votes.fired)
    }

    @Test
    fun `an observer starts in the configured context after every listener has run`() {
        val order = CopyOnWriteArrayList<String>()
        votes.observe { order += "observer ${it.username}" }
        votes.listen { order += "listener ${it.username}" }

        votes.fire("Alex")
        assertEquals(listOf("listener Alex"), order)

        executor.tickUntil { order.size == 2 }
        assertEquals(listOf("listener Alex", "observer Alex"), order)
        assertEquals(ExecutionContext.Global, executor.history.last())
    }

    @Test
    fun `an observer can be made to start in another context`() {
        val async = FakeVotes(scope, ExecutionContext.Async)
        var ran = false
        async.observe { ran = true }

        async.fire("Alex")
        executor.tickUntil { ran }

        assertEquals(ExecutionContext.Async, executor.history.last())
    }

    @Test
    fun `a throwing listener does not stop the others and its failure reaches the test`() {
        val heard = mutableListOf<String>()
        votes.listen { throw IllegalStateException("first") }
        votes.listen { heard += it.username }
        votes.listen { throw IllegalArgumentException("second") }

        val failure = assertThrows<IllegalStateException> { votes.fire("Alex") }

        assertEquals(listOf("Alex"), heard)
        assertTrue(failure.suppressed.single() is IllegalArgumentException)
    }

    @Test
    fun `closing a handle stops its handler`() {
        val heard = mutableListOf<String>()
        val handle = votes.listen { heard += it.username }
        votes.fire("Alex")
        handle.close()
        votes.fire("Steve")

        assertEquals(listOf("Alex"), heard)
        assertEquals(0, votes.handlerCount)
    }

    @Test
    fun `handlers end with the scope they were registered in`() {
        val round = scope.child("round")
        val heard = mutableListOf<String>()
        votes.listen(round) { heard += "round" }
        votes.listen { heard += "plugin" }

        round.close()
        votes.fire("Alex")

        assertEquals(listOf("plugin"), heard)
        assertEquals(1, votes.handlerCount)
    }

    @Test
    fun `registering in a closed scope throws and leaves nothing registered`() {
        val closed = scope.child("closed").also { it.close() }

        assertThrows<IllegalStateException> { votes.observe(closed) { } }
        assertEquals(0, votes.handlerCount)
    }

    @Test
    fun `a vote given whole is delivered unchanged`() {
        var heard: Vote? = null
        votes.listen { heard = it }
        val vote = Vote("TopG", "Steve", null, "", "1765713600", Instant.EPOCH)

        assertSame(vote, votes.fire(vote))
        assertSame(vote, heard)
        assertTrue(failures.isEmpty())
    }
}
