package studio.sculk.entity

import org.bukkit.Input
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/**
 * The movement keys a player holds, as their client last reported them. The client sends them while
 * riding as well as walking, so a plugin can steer a seat, a display or a mob with them; [ahead] and
 * [sideways] fold opposite keys into one direction.
 */
@SculkExperimental
public data class Steering(
    public val forward: Boolean = false,
    public val backward: Boolean = false,
    public val left: Boolean = false,
    public val right: Boolean = false,
    public val jump: Boolean = false,
    public val sneak: Boolean = false,
    public val sprint: Boolean = false,
) {
    /** 1 when only forward is held, -1 when only backward is, otherwise 0. */
    public val ahead: Int get() = direction(forward, backward)

    /** 1 when only left is held, -1 when only right is, otherwise 0. */
    public val sideways: Int get() = direction(left, right)

    /** Whether no key is held. */
    public val isIdle: Boolean get() = this == NONE

    @SculkExperimental
    public companion object {
        /** No key held. */
        public val NONE: Steering = Steering()

        /** The keys in Paper's [input]. */
        public fun of(input: Input): Steering =
            Steering(input.isForward, input.isBackward, input.isLeft, input.isRight, input.isJump, input.isSneak, input.isSprint)

        private fun direction(positive: Boolean, negative: Boolean): Int = when {
            positive == negative -> 0
            positive -> 1
            else -> -1
        }
    }
}

/**
 * A player's key presses, delivered while the handle is open; [Entities.controls] opens it. It ends
 * when it closes, its scope closes or the player quits. Every member is thread-safe; closing is safe
 * to repeat.
 */
@SculkExperimental
public interface Controls : SculkHandle {
    /** The player's UUID. */
    public val rider: UUID

    /** The keys the player holds now; [Steering.NONE] once the handle has ended. */
    public val steering: Steering

    /** True until the handle ends. */
    public val isActive: Boolean
}
