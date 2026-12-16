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
    /**
     * Where the connection came from: the address a proxy's header named, for one through [VoteReceiverSettings.proxies].
     * The proxy's own for one turned away before its header was read, and for [Reason.BAD_PROXY_HEADER].
     */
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

        /**
         * A connection from one of [VoteReceiverSettings.proxies] without a valid PROXY header, or one with a header from an
         * address that is not among them.
         */
        BAD_PROXY_HEADER,

        /** A vote in a protocol the settings switched off. */
        PROTOCOL_DISABLED,

        /** A valid vote the [VoteReceiver.acknowledge] handler refused with [VoteAck.Refuse]. */
        REFUSED,

        /** A valid vote the [VoteReceiver.acknowledge] handler did not answer within [VoteReceiverLimits.readTimeout]. */
        HANDLER_TIMEOUT,

        /** A valid vote the [VoteReceiver.acknowledge] handler threw on, or stopped answering because its scope closed. */
        HANDLER_FAILED,
        ;

        /**
         * What a server owner can do about a rejection for this reason, as one plain English sentence that
         * names no plugin's file or key: a plugin adds its own where the fix lives in its configuration.
         */
        @SculkExperimental
        public val remedy: String
            get() = when (this) {
                BAD_RSA_BLOCK -> "The list encrypted the vote with another public key: give it this receiver's public key."

                BAD_SIGNATURE ->
                    "The list signed the vote with another token: give it the token this receiver holds for it, " +
                        "or the default token."

                UNKNOWN_SERVICE -> "The list's service name has no token and there is no default token: add a token for it."

                BAD_CHALLENGE ->
                    "The vote answered another connection's challenge: a replayed vote or a broken client; " +
                        "nothing to change unless a list reports failed votes."

                PAYLOAD_TOO_LARGE ->
                    "The vote was larger than the receiver accepts: raise the message limit only if a " +
                        "trusted list sends long votes."

                RATE_LIMITED ->
                    "Too many connections came from that address: raise the per-address limit only if a " +
                        "trusted list sends many votes at once."

                TIMEOUT -> "The connection did not finish sending in time: check the network between the list and the server."

                MALFORMED ->
                    "The bytes were not a Votifier vote, often a port scanner, or the voter name was longer than " +
                        "16 characters; nothing to change unless a list reports failed votes."

                CONNECTION_CAP -> "Too many connections were open at once: raise the connection limit if votes arrive in bursts."

                BAD_PROXY_HEADER ->
                    "The proxy in front of the receiver and the receiver disagree: either the proxy does not send the PROXY " +
                        "protocol, or its address is missing from the proxies the receiver trusts."

                PROTOCOL_DISABLED ->
                    "The list used a Votifier protocol the receiver has switched off: switch it on, or " +
                        "give the list the other protocol's key or token."

                REFUSED -> "The plugin could not take the vote, so the list was told it failed; the console names the cause."

                HANDLER_TIMEOUT ->
                    "The plugin did not take the vote in time, so the list was told it failed; a slow " +
                        "database is the usual cause."

                HANDLER_FAILED ->
                    "The plugin failed while taking the vote, or was shutting down, so the list was told " +
                        "it failed; the console names the cause."
            }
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
