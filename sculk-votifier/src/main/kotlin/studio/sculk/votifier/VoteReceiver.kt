package studio.sculk.votifier

import studio.sculk.FailureReporter
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.time.SculkClock
import java.net.InetSocketAddress
import java.time.Instant
import java.util.UUID

/**
 * Votes server lists send straight to this plugin, with no Votifier plugin installed: a Votifier
 * server inside the plugin that speaks protocol v1 (RSA) and v2 (NuVotifier's tokens), so every
 * list works with it. Open one with [open], or with `voteReceiver(runtime, settings)` from
 * `sculk-votifier-paper` or `sculk-votifier-velocity`; test with
 * `studio.sculk.votifier.testing.FakeVoteReceiver`.
 *
 * It is the [Votes] the NuVotifier bridge gives, so code that handles votes runs unchanged on either;
 * only the receiver has [acknowledge], as NuVotifier answers a list before its event fires.
 * Threading: [listen] handlers run on the receiver's own thread for the connection, never a tick
 * thread, after the list has had its answer; [observe] handlers start in their scope's home context,
 * `Global` on a server and `Proxy` on a proxy. Enter the voter's context with `withEntity` before
 * touching them.
 *
 * Owned by the scope it was opened in: [close], or closing that scope, stops accepting, ends every
 * open connection and releases the port before it returns. Handlers registered after that never run.
 */
@SculkExperimental
public interface VoteReceiver :
    Votes,
    SculkHandle {
    /** The address and port the receiver is bound to: the port the system picked when the settings asked for 0. */
    public val address: InetSocketAddress

    /** The connections turned away, each with its reason. */
    public val rejections: VoteRejections

    /**
     * Makes [handler] decide each valid vote before the list is answered, until the handle or [scope]
     * closes, so a plugin can store the vote before a v2 list is told it arrived.
     *
     * [handler] starts in [scope] in `ExecutionContext.Async`, while the connection waits, and must
     * answer within what is left of [VoteReceiverLimits.readTimeout]. [VoteAck.Accept] answers
     * `{"status":"ok"}`, then the [listen] and [observe] handlers run as for any vote.
     * [VoteAck.Refuse] answers an error with its reason; a handler still running at the deadline is
     * cancelled, and one that throws is reported to the receiver's `onFailure`; each answers an error,
     * runs no other handler and is a [VoteRejection] of reason `REFUSED`, `HANDLER_TIMEOUT` or
     * `HANDLER_FAILED`. Cancellation is cooperative, so a write may complete after its vote was
     * answered with an error: store votes so that a second copy is harmless.
     *
     * Protocol v1 has no answer: the handler still runs and decides whether the other handlers do,
     * but the list never learns its result. A waiting connection counts against
     * [VoteReceiverLimits.maxConnections]; once that many wait, new connections are refused as
     * `CONNECTION_CAP` while the receiver keeps accepting.
     *
     * One handler at a time, as a vote has one answer: registering a second while the first is open
     * throws [IllegalStateException], as does registering in a closed scope.
     */
    public fun acknowledge(scope: SculkScope = this.scope, handler: suspend (Vote) -> VoteAck): SculkHandle

    /** The receiver's counters as they are now. */
    public fun health(): VoteReceiverHealth

    @SculkExperimental
    public companion object {
        /**
         * Binds [settings]'s host and port on the calling thread and starts accepting votes in [scope].
         *
         * [uniqueIds] fills each vote's `uniqueId` from its username: it runs on the receiver's thread,
         * must be thread-safe and quick, and must not ask Mojang; the platform functions pass the
         * server's own lookup. [onFailure] hears about handlers that throw, about errors accepting
         * connections, and, while some services have tokens of their own, once about each service
         * name checked against the default token instead, for at most 32 names. A port already in use,
         * an address that does not resolve, settings with a protocol switched on but no key or token
         * for it, or two token names that differ only by case are failures, never exceptions. Throws
         * [IllegalStateException] only when [scope] is already closed.
         */
        public fun open(
            scope: SculkScope,
            settings: VoteReceiverSettings,
            uniqueIds: (String) -> UUID? = { null },
            clock: SculkClock = SculkClock.SYSTEM,
            onFailure: FailureReporter = scope.failures,
        ): SculkResult<VoteReceiver> = EmbeddedVoteReceiver.open(scope, settings, uniqueIds, clock, onFailure)
    }
}

/**
 * A [VoteReceiver]'s counters at one moment, for a health check or `/sculk doctor`. Immutable.
 *
 * [accepted] and [rejected] count since the receiver opened; [rejectedBy] splits [rejected] by
 * reason, holding only the reasons seen. [lastError] is the newest rejection or accept failure, as a
 * sentence with no key or token in it, and [lastErrorAt] when it happened.
 */
@SculkExperimental
public class VoteReceiverHealth(
    public val address: InetSocketAddress,
    public val listening: Boolean,
    public val openConnections: Int,
    public val accepted: Long,
    public val rejected: Long,
    public val rejectedBy: Map<VoteRejection.Reason, Long>,
    public val lastError: String?,
    public val lastErrorAt: Instant?,
) {
    /**
     * One line for a log or a diagnostic finding: where it listens, whether it does, and its counts,
     * with the last error when there was one.
     */
    public fun describe(): String = buildString {
        append(if (listening) "Listening for votes on " else "Not listening for votes on ")
        append(address.hostString).append(':').append(address.port)
        append(": ").append(accepted).append(" accepted, ").append(rejected).append(" rejected")
        if (rejectedBy.isNotEmpty()) {
            append(" (").append(rejectedBy.entries.joinToString(", ") { (reason, count) -> "$count $reason" }).append(')')
        }
        append('.')
        if (lastError != null) append(" Last error at ").append(lastErrorAt).append(": ").append(lastError)
    }

    override fun toString(): String = "VoteReceiverHealth(${describe()})"
}
