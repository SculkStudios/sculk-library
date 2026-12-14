package studio.sculk.votifier

import studio.sculk.annotation.SculkExperimental

/**
 * What the handler registered with [VoteReceiver.acknowledge] decides for one vote: the answer a
 * protocol v2 list is given, and whether the vote reaches the receiver's listeners and observers.
 */
@SculkExperimental
public sealed interface VoteAck {
    /** The vote is kept: the list is answered `{"status":"ok"}`, then the listeners and observers run. */
    @SculkExperimental
    public data object Accept : VoteAck

    /**
     * The vote is not kept: the list is answered with an error carrying [reason], and no listener or
     * observer runs. [reason] reaches the list as written, so it names no secret and no internal
     * detail; it is not blank and at most 256 characters.
     */
    @SculkExperimental
    public class Refuse(public val reason: String) : VoteAck {
        init {
            require(reason.isNotBlank()) { "A refusal names its reason." }
            require(reason.length <= MAX_REASON) { "A refusal reason is at most $MAX_REASON characters, not ${reason.length}." }
        }

        override fun equals(other: Any?): Boolean = other is Refuse && other.reason == reason

        override fun hashCode(): Int = reason.hashCode()

        override fun toString(): String = "Refuse($reason)"

        private companion object {
            private const val MAX_REASON = 256
        }
    }
}
