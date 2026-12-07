package studio.sculk.presentation

import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental

/**
 * Draws the sidebar, nametag and below-name surfaces of a [Huds] in place of the server's
 * scoreboards, as `sculk-presentation-packets` does with packets. The render graph is unchanged:
 * it renders the same templates and calls the [HudBoard] only with what changed.
 */
@SculkExperimental
public interface HudBoards {
    /** The drawing for [player]'s HUD. Called from the thread that shows the HUD; it must only prepare, never send. */
    public fun open(player: Player): HudBoard
}

/**
 * The scoreboard surfaces of one player's HUD. Called on that player's thread. A show that answers
 * false has yielded to another plugin, and the HUD tries it again a second later.
 */
@SculkExperimental
public interface HudBoard {
    /** Shows or changes the player's sidebar: [title] and [lines], top first. */
    public fun sidebar(title: Component, lines: List<Component>): Boolean

    /** Shows or changes what every player sees around this player's name. */
    public fun nametag(prefix: Component, suffix: Component): Boolean

    /** Shows or changes the line every player sees under this player's name. */
    public fun belowName(text: Component): Boolean

    public fun hideSidebar()

    public fun hideNametag()

    public fun hideBelowName()

    /** Removes everything still shown and ends the drawing; the HUD closed or the player left. Closing twice does nothing. */
    public fun close()
}
