package studio.sculk.votifier

import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import java.net.InetAddress
import java.time.Instant

/** The two Votifier protocols a server list may speak. */
@SculkExperimental
public enum class VotifierProtocol {
    /** The original protocol: one RSA-encrypted block, with no answer to the list. */
    V1,

    /** NuVotifier's protocol: a JSON message signed with a shared token, answered with a status. */
    V2,
}

/**
 * A connection a [VoteReceiver] turned away, and why. Immutable. It never carries a key, a token or
 * the bytes received; [service] is the service name the connection claimed, which is untrusted.
 */
@SculkExperimental
public class VoteRejection(
    public val reason: Reason,
    /** Where the connection came from. */
    public val remoteAddress: InetAddress,
    /** The protocol the connection spoke, or null when it was turned away before saying. */
    public val protocol: VotifierProtocol?,
    /** The service name the connection claimed, or null when it named none before it was turned away. */
    public val service: String?,
    /** When the receiver turned it away. */
    public val rejectedAt: Instant,
) {
    /** Why a connection was turned away. */
    @SculkExperimental
    public enum class Reason {
        /** A v1 block that this receiver's private key does not decrypt: the list holds another public key. */
        BAD_RSA_BLOCK,

        /** A v2 message whose signature does not match the service's token: the list holds another token. */
        BAD_SIGNATURE,

        /** A v2 message for a service with no token, while no [VoteReceiverSettings.DEFAULT_SERVICE] token is set. */
        UNKNOWN_SERVICE,

        /** A v2 message answering another connection's challenge: a replay, or a broken client. */
        BAD_CHALLENGE,

        /** A v2 message longer than [VoteReceiverLimits.maxMessageBytes]. */
        PAYLOAD_TOO_LARGE,

        /** More connections from one address than [VoteReceiverLimits.connectionsPerAddress] in one window. */
        RATE_LIMITED,

        /** A connection that did not finish sending within [VoteReceiverLimits.readTimeout]. */
        TIMEOUT,

        /** Bytes that are not a vote in either protocol, or a vote missing a field. */
        MALFORMED,

        /** A connection beyond [VoteReceiverLimits.maxConnections] open at once. */
        CONNECTION_CAP,

        /** A vote in a protocol the settings switched off. */
        PROTOCOL_DISABLED,

        /** A valid vote the [VoteReceiver.acknowledge] handler refused with [VoteAck.Refuse]. */
        REFUSED,

        /** A valid vote the [VoteReceiver.acknowledge] handler did not answer within [VoteReceiverLimits.readTimeout]. */
        HANDLER_TIMEOUT,

        /** A valid vote the [VoteReceiver.acknowledge] handler threw on, or stopped answering because its scope closed. */
        HANDLER_FAILED,
    }

    override fun equals(other: Any?): Boolean = other is VoteRejection &&
        other.reason == reason &&
        other.remoteAddress == remoteAddress &&
        other.protocol == protocol &&
        other.service == service &&
        other.rejectedAt == rejectedAt

    override fun hashCode(): Int = listOf(reason, remoteAddress, protocol, service, rejectedAt).hashCode()

    override fun toString(): String = "VoteRejection($reason from ${remoteAddress.hostAddress}${protocol?.let { " over $it" } ?: ""}" +
        "${service?.let { " for '$it'" } ?: ""} at $rejectedAt)"
}

/**
 * The connections a [VoteReceiver] turns away, with the handler kinds of [Votes]: [listen] runs on a
 * receiver thread and must return quickly; [observe] starts a suspending handler in the handler's
 * scope after every listener. A handler that throws is reported and never stops the others or the
 * receiver.
 *
 * A connection refused while it is being served is reported on the thread that served it. One
 * refused as it arrives, [VoteRejection.Reason.RATE_LIMITED] or [VoteRejection.Reason.CONNECTION_CAP],
 * is reported from the receiver's single reporting thread, and at most once per address and reason in
 * each [VoteReceiverLimits.rateWindow]; while that thread falls behind, further ones are dropped.
 * [VoteReceiver.health] counts every rejection, reported or not.
 */
@SculkExperimental
public interface VoteRejections {
    /** The scope handlers belong to when none is given: the receiver's. */
    public val scope: SculkScope

    /** Runs [handler] for each rejection until the handle or [scope] closes. Registering in a closed scope throws. */
    public fun listen(scope: SculkScope = this.scope, handler: (VoteRejection) -> Unit): SculkHandle

    /**
     * Starts [handler] in [scope] for each rejection, after every [listen] handler has run, until the
     * handle or [scope] closes. Registering in a closed scope throws.
     */
    public fun observe(scope: SculkScope = this.scope, handler: suspend (VoteRejection) -> Unit): SculkHandle
}
