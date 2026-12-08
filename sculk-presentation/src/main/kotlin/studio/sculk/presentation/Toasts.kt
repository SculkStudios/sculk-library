package studio.sculk.presentation

import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec

/** The frame of a toast, and the sound it plays, as for an advancement of that kind. */
@SculkExperimental
public enum class ToastKind {
    TASK,
    GOAL,
    CHALLENGE,
}

/**
 * Toasts in the corner of a player's screen. Paper has no toast API, so the implementation is
 * `PacketToasts` from `sculk-presentation-packets`.
 */
@SculkExperimental
public interface Toasts {
    /**
     * Shows a toast titled [title], a template rendered with [values], with [icon], to [player]. Fails with
     * [SculkFailure.UnsupportedCapability] where the packet backend cannot send one.
     */
    public fun show(
        player: Player,
        title: String,
        icon: ItemSpec,
        kind: ToastKind = ToastKind.TASK,
        values: Map<String, Any?> = emptyMap(),
    ): SculkResult<Unit>
}
