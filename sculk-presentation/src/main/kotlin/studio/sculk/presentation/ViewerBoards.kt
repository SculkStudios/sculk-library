@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation

import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import java.util.UUID

/**
 * [HudBoards] that can change a name for one viewer alone, so a viewer who appears costs a render of the names
 * around them and not of every HUD for everyone. Other boards ask for that whole redraw through [attach].
 */
@SculkInternal
public interface ViewerBoards : HudBoards {
    /**
     * The drawing for [player]'s HUD, as [attach] makes it, except that a viewer who appears and needs their own
     * text of a name already shown is given to [appeared], from any thread. The HUD then renders the name for them
     * alone, on the player's thread, and hands it to the [ViewerBoard].
     */
    public fun open(player: Player, appeared: (viewer: UUID) -> Unit): ViewerBoard
}

/** A [HudBoard] of [ViewerBoards]; called on the HUD player's thread. */
@SculkInternal
public interface ViewerBoard : HudBoard {
    /** Gives [viewer] their own [text] around the player's name; nothing happens when it is not shown or they left. */
    public fun nametagFor(viewer: UUID, text: NametagText)

    /** Gives [viewer] their own [text] under the player's name; nothing happens when it is not shown or they left. */
    public fun belowNameFor(viewer: UUID, text: Component)
}
