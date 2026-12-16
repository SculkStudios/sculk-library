package studio.sculk.presentation

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.Style
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/**
 * Draws the sidebar, nametag and below-name surfaces of a [Huds] in place of the server's
 * scoreboards, as `sculk-presentation-packets` does with packets. The render graph is unchanged:
 * it renders the same templates and calls the [HudBoard] when a surface renders again. Unlike the
 * server's scoreboards, a drawing may give each viewer their own nametag and below-name text.
 */
@SculkExperimental
public interface HudBoards {
    /**
     * The drawing for [player]'s HUD. Called from the thread that shows the HUD; it must only
     * prepare, never send. [redraw], callable from any thread, renders the HUD's surfaces again on
     * the player's thread, for when a viewer appears who needs their own text.
     */
    public fun attach(player: Player, redraw: () -> Unit): HudBoard
}

/** One rendered sidebar line: [text], and [number] at its right in place of the score number, if any. */
@SculkExperimental
public data class SidebarRow(public val text: Component, public val number: Component? = null)

/** What every player sees around one player's name. */
@SculkExperimental
public data class NametagText(public val prefix: Component, public val suffix: Component)

/**
 * A surface's text for one viewer at a time, rendered with the relational placeholders of that
 * viewer and the HUD's player (`PlaceholderRegistry.relational`). Valid only during the call it
 * was passed to, on the HUD player's thread.
 */
@SculkExperimental
public fun interface PerViewer<T : Any> {
    /** The text [viewer] sees, or null when it is the text rendered for everyone. */
    public fun forViewer(viewer: UUID): T?
}

/**
 * The scoreboard surfaces of one player's HUD. Called on that player's thread. A show that answers
 * false has yielded to another plugin, or did not reach the player in full, and the HUD tries it again a second later.
 */
@SculkExperimental
public interface HudBoard {
    /**
     * Shows or changes the player's sidebar: [title] and [rows], top first. A row's number replaces its score
     * number; the others show their score numbers in [numberStyle], or none when it is null.
     */
    public fun sidebar(title: Component, rows: List<SidebarRow>, numberStyle: Style? = null): Boolean

    /**
     * Shows or changes what other players see around this player's name: [text], or for each
     * viewer what [perViewer] gives. Called on every render of the surface when [perViewer] is set,
     * since one viewer's text may change while everyone else's does not.
     */
    public fun nametag(text: NametagText, perViewer: PerViewer<NametagText>? = null): Boolean

    /** Shows or changes the line under this player's name, per viewer as for [nametag]. */
    public fun belowName(text: Component, perViewer: PerViewer<Component>? = null): Boolean

    /** Removes the sidebar; nothing happens when none is shown. */
    public fun hideSidebar()

    /** Restores what other players see around this player's name; nothing happens when it was not changed. */
    public fun hideNametag()

    /** Removes the line under this player's name; nothing happens when none is shown. */
    public fun hideBelowName()

    /** Removes everything still shown and ends the drawing; the HUD closed or the player left. Closing twice does nothing. */
    public fun close()
}
