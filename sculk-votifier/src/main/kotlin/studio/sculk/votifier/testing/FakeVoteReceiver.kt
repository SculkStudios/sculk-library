package studio.sculk.votifier.testing

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import studio.sculk.FailureReporter
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.time.SculkClock
import studio.sculk.votifier.Vote
import studio.sculk.votifier.VoteAck
import studio.sculk.votifier.VoteAcknowledger
import studio.sculk.votifier.VoteHandlers
import studio.sculk.votifier.VoteReceiver
import studio.sculk.votifier.VoteReceiverHealth
import studio.sculk.votifier.VoteReceiverLimits
import studio.sculk.votifier.VoteRejection
import studio.sculk.votifier.VoteRejections
import studio.sculk.votifier.VotifierProtocol
import studio.sculk.votifier.VotifierWire
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/**
 * [VoteReceiver] for tests, with no socket: [fire] delivers a vote and [reject] a rejection as the
 * receiver would, and [health] counts them. Listeners run on the calling thread before [fire] or
 * [reject] returns; observers start in their scope's home context and run when its executor runs
 * them. Every listener runs even when one throws; the first failure is then rethrown, with the others
 * suppressed. Firing after [close] throws, as a closed receiver hears nothing. Thread-safe.
 *
 * With an [acknowledge] handler registered, send votes with [send], which returns the answer a v2
 * list would get; [fire] cannot wait for the handler and throws. The handler is bounded by
 * [limits]' `readTimeout`, the only limit the fake applies, and a handler that throws is reported to
 * [onFailure].
 *
 * To drive a real receiver over loopback instead, send votes with [VotifierTester].
 */
@SculkExperimental
public class FakeVoteReceiver(
    override val scope: SculkScope,
    override val address: InetSocketAddress = InetSocketAddress(InetAddress.getLoopbackAddress(), 8192),
    private val clock: SculkClock = SculkClock.SYSTEM,
    private val limits: VoteReceiverLimits = VoteReceiverLimits(),
    private val onFailure: FailureReporter = scope.failures,
) : VoteReceiver {
    private val votes = VoteHandlers<Vote>()
    private val turnedAway = VoteHandlers<VoteRejection>()
    private val acknowledger = VoteAcknowledger()
    private val delivered = CopyOnWriteArrayList<Vote>()
    private val refused = CopyOnWriteArrayList<VoteRejection>()
    private val closed = AtomicBoolean()

    /** Every vote fired so far, oldest first. */
    public val fired: List<Vote> get() = delivered.toList()

    /** Every rejection so far, oldest first. */
    public val rejected: List<VoteRejection> get() = refused.toList()

    /** How many vote and rejection handlers are registered and not yet closed, for leak checks. */
    public val handlerCount: Int get() = votes.size + turnedAway.size

    /** Whether [close] has run. */
    public val isClosed: Boolean get() = closed.get()

    override val rejections: VoteRejections = object : VoteRejections {
        override val scope: SculkScope get() = this@FakeVoteReceiver.scope

        override fun listen(scope: SculkScope, handler: (VoteRejection) -> Unit): SculkHandle = turnedAway.listen(scope, handler)

        override fun observe(scope: SculkScope, handler: suspend (VoteRejection) -> Unit): SculkHandle = turnedAway.observe(scope, handler)
    }

    init {
        scope.resources.own(this)
    }

    override fun listen(scope: SculkScope, handler: (Vote) -> Unit): SculkHandle = votes.listen(scope, handler)

    override fun observe(scope: SculkScope, handler: suspend (Vote) -> Unit): SculkHandle = votes.observe(scope, handler)

    override fun acknowledge(scope: SculkScope, handler: suspend (Vote) -> VoteAck): SculkHandle = acknowledger.register(scope, handler)

    /** Delivers [vote] to every handler and returns it. */
    public fun fire(vote: Vote): Vote {
        check(!closed.get()) { "The receiver is closed; a closed receiver hears no votes." }
        check(!acknowledger.registered) { "An acknowledging handler is registered and fire cannot wait for it; send the vote with send." }
        delivered += vote
        rethrow(votes.deliver(vote))
        return vote
    }

    /** Delivers a vote from [username] on [service], received now by the clock, and returns it. */
    public fun fire(username: String, service: String = "TestList", uniqueId: UUID? = null, address: String = "127.0.0.1"): Vote {
        val now = clock.now()
        return fire(Vote(service, username, uniqueId, address, now.toEpochMilli().toString(), now))
    }

    /**
     * Sends [vote] as a protocol v2 list would and returns the list's answer, read as
     * [VotifierTester.sendV2] reads it: success for `{"status":"ok"}`, otherwise
     * `SculkFailure.InvalidInput` whose `received` is the error's cause and text. With no [acknowledge]
     * handler this is [fire]. With one, the handler first runs in its scope in `ExecutionContext.Async`,
     * when that scope's executor runs it, so call this from a coroutine the executor drives, such as
     * `FakeExecutor.run`; an accepted vote is then fired, and any other answer is a rejection.
     */
    public suspend fun send(vote: Vote): SculkResult<Unit> {
        check(!closed.get()) { "The receiver is closed; a closed receiver hears no votes." }
        val refusal = acknowledger.start(vote)?.let { decide(vote, it) }
        if (refusal != null) {
            reject(VoteRejection(refusal.reason, InetAddress.getLoopbackAddress(), VotifierProtocol.V2, vote.service, clock.now()))
            return VotifierTester.errorAnswer(address, refusal.reason.name, refusal.text)
        }
        delivered += vote
        rethrow(votes.deliver(vote))
        return SculkResult.ok()
    }

    /** Sends a vote from [username] on [service], received now by the clock, as [send] does, and returns the answer. */
    public suspend fun send(
        username: String,
        service: String = "TestList",
        uniqueId: UUID? = null,
        address: String = "127.0.0.1",
    ): SculkResult<Unit> {
        val now = clock.now()
        return send(Vote(service, username, uniqueId, address, now.toEpochMilli().toString(), now))
    }

    /** The refusal the handler's [answer] amounts to, or null when it accepted the vote. */
    private suspend fun decide(vote: Vote, answer: Deferred<VoteAck>): Refusal? {
        val ack = try {
            withTimeout(limits.readTimeout) { answer.await() }
        } catch (_: TimeoutCancellationException) {
            answer.cancel()
            return Refusal(VoteRejection.Reason.HANDLER_TIMEOUT)
        } catch (_: CancellationException) {
            // The handler's scope closed under it, unless it is the caller that is being cancelled.
            currentCoroutineContext().ensureActive()
            return Refusal(VoteRejection.Reason.HANDLER_FAILED)
        } catch (thrown: Exception) {
            onFailure.report(SculkFailure.OperationFailed("acknowledge a vote from ${vote.username}", thrown))
            return Refusal(VoteRejection.Reason.HANDLER_FAILED)
        }
        return when (ack) {
            VoteAck.Accept -> null
            is VoteAck.Refuse -> Refusal(VoteRejection.Reason.REFUSED, ack.reason)
        }
    }

    private class Refusal(val reason: VoteRejection.Reason, val text: String = VotifierWire.explain(reason))

    /** Delivers [rejection] to every rejection handler and returns it. */
    public fun reject(rejection: VoteRejection): VoteRejection {
        check(!closed.get()) { "The receiver is closed; a closed receiver turns nothing away." }
        refused += rejection
        rethrow(turnedAway.deliver(rejection))
        return rejection
    }

    /** Delivers a rejection for [reason] from [remoteAddress], at the clock's now, and returns it. */
    public fun reject(
        reason: VoteRejection.Reason,
        remoteAddress: InetAddress = InetAddress.getLoopbackAddress(),
        protocol: VotifierProtocol? = VotifierProtocol.V2,
        service: String? = null,
    ): VoteRejection = reject(VoteRejection(reason, remoteAddress, protocol, service, clock.now()))

    override fun health(): VoteReceiverHealth {
        val rejections = refused.toList()
        val last = rejections.lastOrNull()
        return VoteReceiverHealth(
            address = address,
            listening = !closed.get(),
            openConnections = 0,
            accepted = delivered.size.toLong(),
            rejected = rejections.size.toLong(),
            rejectedBy = rejections.groupingBy { it.reason }.eachCount().mapValues { it.value.toLong() },
            lastError = last?.let { "${it.reason} from ${it.remoteAddress.hostAddress}" },
            lastErrorAt = last?.rejectedAt,
        )
    }

    override fun close() {
        closed.set(true)
    }

    private fun rethrow(failures: List<Exception>) {
        val first = failures.firstOrNull() ?: return
        failures.drop(1).forEach(first::addSuppressed)
        throw first
    }
}
