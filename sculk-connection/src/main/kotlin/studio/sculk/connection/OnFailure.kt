package studio.sculk.connection

import net.kyori.adventure.text.Component
import studio.sculk.annotation.SculkExperimental

/**
 * What a login gate, a preload or a configuration step does when it throws or runs past its timeout.
 * Either way the failure is logged with the player's name and the step's name.
 *
 * The default is [deny]: a player whose data did not load would otherwise play with none, and a
 * premium plugin's data (ranks, purchases, punishments) is exactly what must not silently go
 * missing. Choose [Allow] only for a step whose absence is harmless, such as a cosmetic preference.
 */
@SculkExperimental
public sealed interface OnFailure {
    /** Logs the failure and lets the player continue without what the step would have provided. */
    @SculkExperimental
    public data object Allow : OnFailure

    /** Logs the failure and disconnects the player with [reason]. */
    @SculkExperimental
    public class Deny(public val reason: Component) : OnFailure

    @SculkExperimental
    public companion object {
        /** The message [deny] shows: plain, with no detail of what failed. */
        public val DEFAULT_REASON: Component =
            Component.text("We could not load your data. Please try again in a moment.")

        /** [Deny] with [DEFAULT_REASON]: the default of every gate, preload and step. */
        public val deny: OnFailure = Deny(DEFAULT_REASON)
    }
}
