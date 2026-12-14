package studio.sculk.votifier.testing

import kotlinx.coroutines.awaitCancellation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import studio.sculk.votifier.Vote
import studio.sculk.votifier.VoteAck
import studio.sculk.votifier.VoteReceiver
import studio.sculk.votifier.VoteReceiverLimits
import studio.sculk.votifier.VoteRejection
import java.time.Instant
import kotlin.time.Duration.Companion.milliseconds

class FakeVoteReceiverTest {
    private val executor = FakeExecutor()
    private val scope = SculkScope.root("plugin", executor) { }
    private val clock = FakeClock(Instant.parse("2026-12-14T12:00:00Z"))
    private val receiver = FakeVoteReceiver(scope, clock = clock)

    private fun rewardEveryVote(votes: VoteReceiver, rewarded: MutableList<String>) {
        votes.listen { rewarded += it.username }
    }

    @Test
    fun `code written against VoteReceiver hears the votes the fake fires`() {
        val rewarded = mutableListOf<String>()
        rewardEveryVote(receiver, rewarded)

        val vote = receiver.fire("Steve", service = "TopG")

        assertEquals(listOf("Steve"), rewarded)
        assertEquals(listOf(vote), receiver.fired)
        assertEquals(clock.now(), vote.receivedAt)
    }

    @Test
    fun `rejections reach their handlers and are counted in the health by reason`() {
        val heard = mutableListOf<VoteRejection.Reason>()
        receiver.rejections.listen { heard += it.reason }
        receiver.fire("Steve")

        receiver.reject(VoteRejection.Reason.BAD_SIGNATURE, service = "TopG")
        receiver.reject(VoteRejection.Reason.RATE_LIMITED, protocol = null)
        val health = receiver.health()

        assertEquals(listOf(VoteRejection.Reason.BAD_SIGNATURE, VoteRejection.Reason.RATE_LIMITED), heard)
        assertEquals(1, health.accepted)
        assertEquals(2, health.rejected)
        assertEquals(mapOf(VoteRejection.Reason.BAD_SIGNATURE to 1L, VoteRejection.Reason.RATE_LIMITED to 1L), health.rejectedBy)
        assertEquals(clock.now(), health.lastErrorAt)
    }

    @Test
    fun `a throwing listener does not stop the others and its failure reaches the test`() {
        val heard = mutableListOf<String>()
        receiver.listen { throw IllegalStateException("first") }
        receiver.listen { heard += it.username }

        assertThrows<IllegalStateException> { receiver.fire("Alex") }
        assertEquals(listOf("Alex"), heard)
    }

    @Test
    fun `closing the scope closes the fake, which then refuses to fire`() {
        val vote = Vote("TopG", "Steve", null, "", "1", Instant.EPOCH)
        receiver.listen { }

        scope.close()

        assertTrue(receiver.isClosed)
        assertFalse(receiver.health().listening)
        assertEquals(0, receiver.handlerCount)
        assertThrows<IllegalStateException> { receiver.fire(vote) }
    }

    @Test
    fun `send with no acknowledging handler fires the vote and answers ok`() {
        val voters = mutableListOf<String>()
        receiver.listen { voters += it.username }

        val answer = executor.run { receiver.send("Steve", service = "TopG") }

        assertEquals(SculkResult.ok(), answer)
        assertEquals(listOf("Steve"), voters)
    }

    @Test
    fun `an accepting handler runs in Async before the listeners, and the answer is ok`() {
        val order = mutableListOf<String>()
        receiver.acknowledge { vote ->
            order += "acknowledge ${vote.username}"
            VoteAck.Accept
        }
        receiver.listen { order += "listener ${it.username}" }

        val answer = executor.run { receiver.send("Steve") }

        assertEquals(SculkResult.ok(), answer)
        assertEquals(listOf("acknowledge Steve", "listener Steve"), order)
        assertTrue(ExecutionContext.Async in executor.history)
        assertEquals(1, receiver.health().accepted)
    }

    @Test
    fun `a refusal is the answer the tester would read, a rejection, and no listener runs`() {
        val voters = mutableListOf<String>()
        receiver.listen { voters += it.username }
        receiver.acknowledge { VoteAck.Refuse("Votes are paused.") }

        val answer = executor.run { receiver.send("Steve", service = "TopG") }

        assertEquals("REFUSED: Votes are paused.", assertInstanceOf(SculkFailure.InvalidInput::class.java, answer).received)
        assertTrue(voters.isEmpty() && receiver.fired.isEmpty())
        val rejection = receiver.rejected.single()
        assertEquals(VoteRejection.Reason.REFUSED, rejection.reason)
        assertEquals("TopG", rejection.service)
    }

    @Test
    fun `a handler that outlasts the read timeout is answered as a timeout`() {
        val slow = FakeVoteReceiver(scope, clock = clock, limits = VoteReceiverLimits(readTimeout = 50.milliseconds))
        slow.acknowledge { awaitCancellation() }

        val answer = executor.run { slow.send("Steve") }

        val received = assertInstanceOf(SculkFailure.InvalidInput::class.java, answer).received
        assertTrue(received.startsWith("HANDLER_TIMEOUT"), received)
        assertEquals(mapOf(VoteRejection.Reason.HANDLER_TIMEOUT to 1L), slow.health().rejectedBy)
    }

    @Test
    fun `a handler that throws is reported and answered as a failure`() {
        val reported = mutableListOf<SculkFailure>()
        val failing = FakeVoteReceiver(scope, clock = clock, onFailure = { reported += it })
        failing.acknowledge { throw IllegalStateException("database down") }

        val answer = executor.run { failing.send("Steve") }

        val received = assertInstanceOf(SculkFailure.InvalidInput::class.java, answer).received
        assertTrue(received.startsWith("HANDLER_FAILED"), received)
        assertEquals("database down", assertInstanceOf(SculkFailure.OperationFailed::class.java, reported.single()).cause.message)
        assertEquals(VoteRejection.Reason.HANDLER_FAILED, failing.rejected.single().reason)
    }

    @Test
    fun `fire refuses while an acknowledging handler is registered, as it cannot wait for the answer`() {
        val handle = receiver.acknowledge { VoteAck.Accept }

        assertThrows<IllegalStateException> { receiver.fire("Steve") }
        handle.close()
        receiver.fire("Steve")
    }
}
