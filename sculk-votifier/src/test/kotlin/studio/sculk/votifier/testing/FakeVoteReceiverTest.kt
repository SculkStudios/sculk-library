package studio.sculk.votifier.testing

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import studio.sculk.votifier.Vote
import studio.sculk.votifier.VoteReceiver
import studio.sculk.votifier.VoteRejection
import java.time.Instant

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
}
