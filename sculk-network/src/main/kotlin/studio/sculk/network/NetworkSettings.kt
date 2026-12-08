package studio.sculk.network

import studio.sculk.Secret
import studio.sculk.SecretPolicy
import studio.sculk.annotation.SculkExperimental
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * How one node joins the network.
 *
 * [node] is this node's name: on a backend, the name the proxy gives it in its server list; on a
 * proxy, [Network.PROXY]. Names are 1 to 64 letters, digits, `_`, `.` or `-`, and unique.
 * [secret] signs and checks every frame; every node shares it, and it meets [SecretPolicy]: at least
 * 32 bytes.
 * Every node holding it can sign a frame in any node's name, so a frame's sender is only as
 * trustworthy as the least trusted node; give each node an [identity] when one could be compromised.
 * Use a dedicated random secret, never Velocity's `forwarding.secret`: plugin config leaks more
 * easily than the proxy's own files, and whoever learns the forwarding secret can log in to a
 * backend as any UUID.
 * [maxPayload] bounds an encoded message; the transport's own limit applies as well. A request
 * without a timeout of its own waits [requestTimeout]. A frame older than [maxFrameAge], or from
 * further than that in the future, is refused, and so is a frame seen before within that window.
 * A listener or responder handler that runs longer than [handlerTimeout] is cancelled and reported
 * as a [studio.sculk.SculkFailure.Timeout], so one stuck handler cannot hold up the messages queued
 * behind it from that sender for good; a responder answers the requester with that failure. A
 * handler that changes state should make the change atomic, such as in one database transaction,
 * since it can be cancelled part-way.
 * [replayCapacity] is how many frames a node remembers to spot repeats; every frame stays
 * remembered for twice [maxFrameAge], and a node that receives more than [replayCapacity] in that
 * time refuses the rest rather than forget one a replay could reuse. The default holds 100 000,
 * over 800 frames a second with the default age.
 *
 * Anything else throws [IllegalArgumentException].
 */
@SculkExperimental
public class NetworkSettings(
    public val node: String,
    public val secret: Secret,
    public val maxPayload: Int = DEFAULT_MAX_PAYLOAD,
    public val requestTimeout: Duration = 5.seconds,
    public val maxFrameAge: Duration = 60.seconds,
    public val identity: NodeIdentity? = null,
    public val replayCapacity: Int = DEFAULT_REPLAY_CAPACITY,
    public val handlerTimeout: Duration = 30.seconds,
) {
    init {
        requireNodeName(node)
        SecretPolicy.require(secret, "network secret")
        require(maxPayload in 1..MAX_PAYLOAD_LIMIT) { "maxPayload is between 1 and $MAX_PAYLOAD_LIMIT bytes, not $maxPayload." }
        require(requestTimeout.isPositive() && requestTimeout.isFinite()) { "requestTimeout is positive and finite, not $requestTimeout." }
        require(maxFrameAge.isPositive() && maxFrameAge.isFinite()) { "maxFrameAge is positive and finite, not $maxFrameAge." }
        require(replayCapacity >= 1) { "replayCapacity is at least 1, not $replayCapacity." }
        require(handlerTimeout.isPositive() && handlerTimeout.isFinite()) { "handlerTimeout is positive and finite, not $handlerTimeout." }
    }

    override fun toString(): String = "NetworkSettings(node=$node, secret=${Secret.REDACTED}, maxPayload=$maxPayload)"

    @SculkExperimental
    public companion object {
        /** Fits a plugin message, the smallest frame any transport carries, with room for the header. */
        public const val DEFAULT_MAX_PAYLOAD: Int = 32_000

        /** No transport carries a message above 16 MiB. */
        public const val MAX_PAYLOAD_LIMIT: Int = 16 * 1024 * 1024

        public const val DEFAULT_REPLAY_CAPACITY: Int = 100_000

        private val NODE = Regex("""[A-Za-z0-9_.-]{1,64}""")

        /** Throws [IllegalArgumentException] unless [name] is a valid node name. */
        public fun requireNodeName(name: String) {
            require(NODE.matches(name)) { "A node name is 1 to 64 letters, digits, '_', '.' or '-', not '$name'." }
        }
    }
}
