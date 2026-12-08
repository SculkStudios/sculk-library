package studio.sculk.network

import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental

/** Why a network operation did not complete, beyond a timeout or a thrown transport error. */
@SculkExperimental
public sealed class NetworkFailure : SculkFailure() {
    /** Nothing can carry a frame to [node] now, for [reason]. Nothing was queued. */
    @SculkExperimental
    public class NoCarrier(public val node: String, public val reason: String) : NetworkFailure() {
        override val message: String get() = "Nothing can carry a message to $node now: $reason."
        override val hint: String
            get() = "Plugin messages need a player on the server at each end; sculk-network-valkey reaches servers with nobody online."
    }

    /** An encoded message of [size] bytes is above the [limit] of this network and its transport. */
    @SculkExperimental
    public class TooLarge(public val type: String, public val size: Int, public val limit: Int) : NetworkFailure() {
        override val message: String get() = "A $type message is $size bytes, above the limit of $limit."
    }

    /** [node] answered that it has no handler for requests of [type]. */
    @SculkExperimental
    public class NoResponder(public val node: String, public val type: String) : NetworkFailure() {
        override val message: String get() = "$node has no handler for $type requests."
        override val hint: String get() = "Install the plugin that answers $type on $node, or check the node name."
    }

    /**
     * [node] dropped [what] on arrival to stay within its bounds. Reported to the network's
     * `onFailure`, never returned to a sender, which cannot tell a drop from a loss.
     */
    @SculkExperimental
    public class Dropped(public val node: String, public val what: String, override val hint: String? = null) : NetworkFailure() {
        override val message: String get() = "$node dropped $what."
    }

    /** [node] answered a request with a failure, described as [reason]. */
    @SculkExperimental
    public class Remote(public val node: String, public val type: String, public val reason: String) : NetworkFailure() {
        override val message: String get() = "$node could not answer $type: $reason"
    }
}
