package studio.sculk.scene

import net.kyori.adventure.text.Component
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.text.Text
import java.util.UUID

/**
 * Draws one text display's text differently for each viewer while the entity stays shared, the seam
 * ADR-0032 leaves for a packet module. Paper has no per-viewer metadata, so an implementation rewrites
 * what the server sends; `sculk-scenes-packets` does it through whichever packet backend is installed.
 * Hand one to `Scenes(..., texts = ...)` and per-viewer text works with `Visibility.Everyone`.
 *
 * Thread-safe: [attach] is called on the region thread spawning the entity, before any client is
 * sent it, and must not block or touch the world.
 */
@SculkExperimental
public interface ViewerTexts {
    /**
     * Starts drawing the text of text display [entityId] in world [world] per viewer. Every client the
     * server sends the entity to gets [render] of its viewer instead of the entity's own text. An
     * implementation calls [render] on the viewer's own thread, never a network thread, so a slow
     * placeholder stalls no connection; until it returns, the client sees the entity's own text.
     * Closing the returned handle stops it; the entity's own text shows again.
     */
    public fun attach(world: UUID, entityId: Int, render: (UUID) -> Component): ViewerText
}

/** One text display drawn per viewer by a [ViewerTexts]. Thread-safe. */
@SculkExperimental
public interface ViewerText : SculkHandle {
    /** The viewers whose clients have the entity now. May be a live view: copy it to keep one moment's viewers. */
    public val viewers: Set<UUID>

    /** Sends [text] to [viewer], if their client has the entity and was last sent something else. */
    public fun send(viewer: UUID, text: Component)
}

/**
 * A [ViewerText] that knows which of two texts was rendered first, so one that took long never replaces a newer one, such
 * as the first text of a client that lost the display and got it again meanwhile.
 */
@SculkInternal
public interface RenderedText : ViewerText {
    /**
     * Runs [render] here and now and sends what it gives to [viewer], as [send] does, unless their client lost the display
     * since it began or got a text whose render began later. Renders nothing for a viewer without the display.
     */
    public fun redraw(viewer: UUID, render: () -> Component)
}

/**
 * Sends [template] rendered with [text] to [viewer], as [ViewerText.send] sends a component. [template]
 * is trusted MiniMessage; [values] enter it as placeholders, never parsed as markup.
 */
@SculkExperimental
public fun ViewerText.send(viewer: UUID, template: String, values: Map<String, Any?> = emptyMap(), text: Text = Text.DEFAULT) {
    send(viewer, text.render(template, values))
}
