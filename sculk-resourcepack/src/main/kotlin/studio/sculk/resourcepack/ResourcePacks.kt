package studio.sculk.resourcepack

import studio.sculk.annotation.SculkExperimental
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Resource packs for one plugin: the [joinPacks] every player is sent while connecting, and a
 * [PackStack] per player for packs offered later.
 *
 * Thread-safe: every member may be called from any thread and returns at once. Packets are sent from
 * the player's own thread; statuses arrive on network threads.
 */
@SculkExperimental
public interface ResourcePacks {
    /** How [joinPacks] reach a connecting player on this server, picked by probing its API. */
    public val delivery: PackDelivery

    /** The packs every connecting player is sent, in order, each with its policy. */
    public val joinPacks: List<JoinPack>

    /**
     * The packs offered to the player with [playerId] since they started connecting, or null when no
     * such player is connecting or online. A player's stack ends when they leave.
     */
    public fun stack(playerId: UUID): PackStack?
}

/**
 * The packs one player has been offered, newest offer per pack id. Thread-safe.
 */
@SculkExperimental
public interface PackStack {
    public val playerId: UUID

    /** The latest attempt per pack, in the order the packs were first offered. */
    public val attempts: List<PackAttempt>

    /** The latest attempt for pack [id], or null when it was never offered. */
    public fun attempt(id: UUID): PackAttempt?

    /**
     * Offers [pack] beside the player's other packs and returns the new attempt. An earlier attempt for
     * the same id that is not terminal ends [PackState.DISCARDED], as the client drops it. When the
     * player has left, the attempt is already [PackState.DISCONNECTED]. A queued send or removal
     * superseded by this offer is skipped on the player thread.
     */
    public fun offer(pack: PackDescriptor): PackAttempt

    /** Tells the client to drop pack [id]; its attempt ends [PackState.REMOVED] unless terminal. False for a missing id or closed stack. */
    public fun remove(id: UUID): Boolean
}

/** How join packs reach a connecting player. */
@SculkExperimental
public enum class PackDelivery {
    /**
     * Paper 1.21.7 and later: during the configuration phase, through `AsyncPlayerConnectionConfigureEvent`.
     * The player stays on the loading screen until every join pack is terminal or timed out, so they
     * enter the world with the packs applied, and a kick never shows them the world.
     */
    CONFIGURATION,

    /**
     * Older servers: as the player joins. A pack whose policy waits holds the player in place (no
     * movement, interaction, damage, item drops or commands) until it is terminal or timed out.
     */
    JOIN,
}

/** A pack sent to every connecting player, and what to do when it does not load. */
@SculkExperimental
public class JoinPack(public val pack: PackDescriptor, public val policy: RequiredPackPolicy = RequiredPackPolicy.Allow) {
    override fun toString(): String = "JoinPack(${pack.id}, $policy)"
}

/**
 * What happens to a player while and after a join pack is applied. Each timeout starts at that
 * pack's offer, so waits overlap. Policies are evaluated in the order the packs were declared.
 */
@SculkExperimental
public sealed class RequiredPackPolicy {
    /** Sends the pack and lets the player in at once, whatever they answer. */
    @SculkExperimental
    public data object Allow : RequiredPackPolicy()

    /** Holds the player until the pack is terminal or [timeout] passes, then lets them in either way. */
    @SculkExperimental
    public class Hold(public val timeout: Duration = DEFAULT_TIMEOUT) : RequiredPackPolicy() {
        init {
            requirePositive(timeout)
        }

        override fun equals(other: Any?): Boolean = other is Hold && other.timeout == timeout

        override fun hashCode(): Int = timeout.hashCode()

        override fun toString(): String = "Hold($timeout)"
    }

    /**
     * Holds the player until the pack is terminal, and disconnects them with [message] unless it ended
     * [PackState.LOADED] within [timeout]. [message] is a trusted MiniMessage template with the
     * placeholders `<player>` and `<state>` (the final [PackState], or `TIMED_OUT`), both unparsed.
     */
    @SculkExperimental
    public class Kick(public val message: String, public val timeout: Duration = DEFAULT_TIMEOUT) : RequiredPackPolicy() {
        init {
            requirePositive(timeout)
        }

        override fun equals(other: Any?): Boolean = other is Kick && other.message == message && other.timeout == timeout

        override fun hashCode(): Int = 31 * message.hashCode() + timeout.hashCode()

        override fun toString(): String = "Kick($message, $timeout)"
    }

    @SculkExperimental
    public companion object {
        /** Long enough for a large pack on a slow connection. */
        public val DEFAULT_TIMEOUT: Duration = 2.minutes

        private fun requirePositive(timeout: Duration) {
            require(timeout.isPositive() && timeout.isFinite()) { "A pack timeout is positive and finite, not $timeout." }
        }
    }
}
