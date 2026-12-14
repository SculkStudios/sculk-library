package studio.sculk.votifier.testing

import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.time.SculkClock
import studio.sculk.votifier.Vote
import studio.sculk.votifier.VoteHandlers
import studio.sculk.votifier.VoteReceiver
import studio.sculk.votifier.VoteReceiverHealth
import studio.sculk.votifier.VoteRejection
import studio.sculk.votifier.VoteRejections
import studio.sculk.votifier.VotifierProtocol
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [VoteReceiver] for tests, with no socket: [fire] delivers a vote and [reject] a rejection as the
 * receiver would, and [health] counts them. Listeners run on the calling thread before [fire] or
 * [reject] returns; observers start in their scope's home context and run when its executor runs
 * them. Every listener runs even when one throws; the first failure is then rethrown, with the others
 * suppressed. Firing after [close] throws, as a closed receiver hears nothing. Thread-safe.
 *
 * To drive a real receiver over loopback instead, send votes with [VotifierTester].
 */
@SculkExperimental
public class FakeVoteReceiver(
    override val scope: SculkScope,
    override val address: InetSocketAddress = InetSocketAddress(InetAddress.getLoopbackAddress(), 8192),
    private val clock: SculkClock = SculkClock.SYSTEM,
) : VoteReceiver {
    private val votes = VoteHandlers<Vote>()
    private val turnedAway = VoteHandlers<VoteRejection>()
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

    /** Delivers [vote] to every handler and returns it. */
    public fun fire(vote: Vote): Vote {
        check(!closed.get()) { "The receiver is closed; a closed receiver hears no votes." }
        delivered += vote
        rethrow(votes.deliver(vote))
        return vote
    }

    /** Delivers a vote from [username] on [service], received now by the clock, and returns it. */
    public fun fire(username: String, service: String = "TestList", uniqueId: UUID? = null, address: String = "127.0.0.1"): Vote {
        val now = clock.now()
        return fire(Vote(service, username, uniqueId, address, now.toEpochMilli().toString(), now))
    }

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
