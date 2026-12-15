package studio.sculk.network

import kotlinx.coroutines.future.future
import studio.sculk.FailureReporter
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.capability.Capability
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.time.SculkClock
import java.util.concurrent.CompletableFuture
import kotlin.time.Duration

/**
 * This node's place in a network of servers and a proxy: typed messages, requests answered by one
 * node, and the frames that carry them.
 *
 * Every frame is versioned, size-limited and signed with the shared secret (HMAC-SHA256), and a
 * frame is checked before anything in it is decoded. A frame that fails a check is dropped and
 * counted in [stats], never thrown, so a client forging frames over plugin messaging cannot reach a
 * handler. Sending never queues: with nothing to carry a frame, it fails with
 * [NetworkFailure.NoCarrier]. Every member may be called from any thread; [send], [broadcast] and
 * [request] suspend in the caller's context and need no particular one.
 *
 * The network belongs to the runtime it was opened on and closes with its plugin scope; closing it
 * stops its handlers and fails requests still waiting with [studio.sculk.SculkFailure.Closed].
 */
@SculkExperimental
public interface Network : SculkHandle {
    /** This node's name. */
    public val node: String

    /** Whether a frame to [node] could leave now, and what carries it; see [NetworkTransport.carrier]. */
    public fun carrier(node: String): Capability<Carrier>

    /**
     * Sends [message] to [to]. Success means the frame left this node, not that a handler ran.
     *
     * Delivery is at most once: a frame is never retried, and one lost on the way, such as when the
     * player carrying a plugin message leaves, is gone without a word. Frames from one node may also
     * arrive out of order, since plugin messages ride on whichever player's connection is at hand. So
     * a message is for news that may be missed, never for moving state: a transfer of money, items or
     * a player's data goes through [request] with an idempotency key, which says whether it landed.
     */
    public suspend fun <T : Any> send(to: String, type: MessageType<T>, message: T): SculkResult<Unit>

    /** Sends [message] to every node the transport reaches, never back to this one. */
    public suspend fun <T : Any> broadcast(type: MessageType<T>, message: T): SculkResult<Unit>

    /**
     * Asks [to] and waits up to [timeout], or the settings' request timeout when null, for its answer.
     * Fails with [studio.sculk.SculkFailure.Timeout] when no answer arrives in time,
     * [NetworkFailure.NoResponder] when [to] has no handler for [type], [NetworkFailure.Remote] when
     * its handler failed, and [NetworkFailure.NoCarrier] when the request cannot leave.
     *
     * A `Timeout` means the outcome is unknown: the request may never have arrived, or the handler
     * may have run, or still be running, and its answer been lost. The responder never cuts its
     * handler off at the deadline; it only drops an answer that comes too late. So a request that
     * changes state, such as a transfer, carries an [idempotencyKey] that names that one change, and
     * is retried with the same key: the responder runs its handler once per key from this node and
     * answers every retry with the first run's result, for ten minutes after it ended or until 10 000
     * later keys were answered, whichever comes first. A retry under a new key is a new change. The
     * responder remembers keys only while its node is open: one that restarts between the change and the retry runs its handler again, so a change of
     * money or items also carries its own id in [request], which the handler stores in the same database
     * transaction as the change and refuses the second time. Throws [IllegalArgumentException] for a key that
     * is empty or longer than 64 characters.
     */
    public suspend fun <Q : Any, R : Any> request(
        to: String,
        type: RequestType<Q, R>,
        request: Q,
        timeout: Duration? = null,
        idempotencyKey: String? = null,
    ): SculkResult<R>

    /**
     * Runs [handler] in [context] for each [type] message that arrives, with the sender's node name.
     * Messages from one sender run one at a time, in the order they arrived; messages from different
     * senders may run at once. At most 1024 wait per sender; past that, new ones are dropped, counted
     * in [NetworkStats.unhandled] and logged. One handler per type: a second throws [IllegalStateException]. A context the platform does not
     * support throws [IllegalArgumentException]. A handler that throws is logged and the next
     * message still runs. Closing the returned handle removes the handler.
     */
    public fun <T : Any> listen(
        type: MessageType<T>,
        context: ExecutionContext,
        handler: suspend (from: String, message: T) -> Unit,
    ): SculkHandle

    /**
     * Answers [type] requests by running [handler] in [context]; its result goes back to the
     * requester, a failure as [NetworkFailure.Remote] with its description. A handler that throws is
     * logged and answers with a failure. A handler always runs to the end, even past the requester's
     * timeout, so it is never cut off half-way through a change; an answer after the timeout is
     * dropped. A request with an idempotency key runs [handler] once per key and sender, and repeats
     * of it get the same answer (see [request]). Registration follows the rules of [listen].
     */
    public fun <Q : Any, R : Any> respond(
        type: RequestType<Q, R>,
        context: ExecutionContext,
        handler: suspend (from: String, request: Q) -> SculkResult<R>,
    ): SculkHandle

    /** Counters since the node opened. */
    public fun stats(): NetworkStats

    @SculkExperimental
    public companion object {
        /** The node name of the proxy. */
        public const val PROXY: String = "proxy"

        /** The address that reaches every node. */
        public const val BROADCAST: String = "*"

        /**
         * Opens this server's node, [NetworkSettings.node], on [transport], owned by [scope]: it closes
         * with the scope at the latest, and may be closed earlier. [transport] then belongs to the
         * network. Messages dropped on arrival ([NetworkFailure.Dropped]) and handlers that throw are reported
         * to [onFailure], by default the scope's [SculkScope.failures]; [clock] stamps and ages frames.
         * Fails when the transport cannot start receiving, such as an unreachable Valkey server.
         * Throws [IllegalStateException] when [scope] is already closed.
         */
        public suspend fun open(
            scope: SculkScope,
            settings: NetworkSettings,
            transport: NetworkTransport,
            clock: SculkClock = SculkClock.SYSTEM,
            onFailure: FailureReporter = scope.failures,
        ): SculkResult<Network> = NetworkNode.open(scope, settings, transport, clock, onFailure)

        /** [open] for Java: runs in [scope] and completes the future with the network or why it could not open. */
        @JvmStatic
        @JvmOverloads
        public fun openAsync(
            scope: SculkScope,
            settings: NetworkSettings,
            transport: NetworkTransport,
            clock: SculkClock = SculkClock.SYSTEM,
            onFailure: FailureReporter = scope.failures,
        ): CompletableFuture<SculkResult<Network>> = scope.future { open(scope, settings, transport, clock, onFailure) }
    }
}
