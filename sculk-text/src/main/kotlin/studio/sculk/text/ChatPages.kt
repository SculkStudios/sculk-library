package studio.sculk.text

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.JoinConfiguration
import studio.sculk.ResourceScope
import studio.sculk.annotation.SculkExperimental
import java.util.UUID

/** The words on a [ChatPages] footer; the defaults are English, so pass your own translations. */
@SculkExperimental
public class ChatPageLabels(
    /** The arrow to the page before. */
    public val previous: Component = Component.text("« Previous"),
    /** The arrow to the page after. */
    public val next: Component = Component.text("Next »"),
    /** Which page this is, from one, and how many there are. */
    public val page: (number: Int, count: Int) -> Component = { number, count -> Component.text("Page $number of $count") },
)

/**
 * A list shown in chat a page at a time, `/help`-style: a page of lines, then a footer with a clickable arrow on
 * each side and the page number between them, laid out with [widths] so the arrows sit at the ends of the chat
 * line. Immutable; [entries] is copied.
 *
 * ```kotlin
 * val warps = ChatPages(server.warps.sortedBy { it.name }, perPage = 8)
 * warps.show(player, 0, callbacks, scope) { warp -> text.render("<primary><name>", "name" to warp.name) }
 * ```
 *
 * Throws [IllegalArgumentException] for a [perPage] below one.
 */
@SculkExperimental
public class ChatPages<T>(
    entries: List<T>,
    /** Lines on one page. */
    public val perPage: Int = 8,
    private val widths: GlyphWidths = GlyphWidths.DEFAULT,
    private val labels: ChatPageLabels = ChatPageLabels(),
) {
    private val entries = entries.toList()

    init {
        require(perPage >= 1) { "a chat page holds at least one line, not $perPage" }
    }

    /** How many pages there are; one for an empty list. */
    public val count: Int = maxOf(1, (this.entries.size + perPage - 1) / perPage)

    /** The entries of [page], from zero, clamped to the pages that exist. */
    public fun entries(page: Int): List<T> {
        val shown = page.coerceIn(0, count - 1)
        return entries.subList(shown * perPage, minOf(shown * perPage + perPage, entries.size))
    }

    /**
     * Page [page] as one component of lines: [title] when given, each entry drawn by [line], and the footer
     * when there is more than one page. [turn] gives the click for an arrow to a page number, or null to show
     * the arrow without one; the arrow to a page that does not exist is left out.
     */
    public fun render(page: Int, title: Component? = null, turn: (page: Int) -> TextAction?, line: (T) -> Component): Component {
        val shown = page.coerceIn(0, count - 1)
        val lines = listOfNotNull(title) + entries(shown).map(line) + listOfNotNull(footer(shown, turn))
        return Component.join(JoinConfiguration.newlines(), lines)
    }

    /**
     * Sends page [page] to [audience], with arrows that send the page they lead to: each a callback of
     * [callbacks] owned by [scope], for [player] only when given, alive for the callbacks' default lifetime.
     */
    public fun show(
        audience: Audience,
        page: Int,
        callbacks: ClickCallbacks,
        scope: ResourceScope,
        title: Component? = null,
        player: UUID? = null,
        line: (T) -> Component,
    ) {
        audience.sendMessage(
            render(page, title, { target ->
                callbacks.register(CallbackOptions(uses = 1, player = player), scope) { click ->
                    show(click.audience, target, callbacks, scope, title, player, line)
                }.action
            }, line),
        )
    }

    // The arrows at the ends of the chat line and the page number centred between them.
    private fun footer(page: Int, turn: (Int) -> TextAction?): Component? {
        if (count == 1) return null
        val previous = if (page > 0) labels.previous.clickable(turn(page - 1)) else Component.empty()
        val next = if (page < count - 1) labels.next.clickable(turn(page + 1)) else Component.empty()
        val middle = labels.page(page + 1, count)
        val space = widths.width(' ').coerceAtLeast(1)
        val free = GlyphWidths.CHAT_WIDTH - widths.width(previous) - widths.width(middle) - widths.width(next)
        // The page number sits centred on the line whether or not an arrow precedes it; the next arrow ends the line.
        val left = (GlyphWidths.CHAT_WIDTH - widths.width(middle)) / 2 - widths.width(previous)
        val leftSpaces = (left / space).coerceAtLeast(1)
        val rightSpaces = ((free - leftSpaces * space) / space).coerceAtLeast(1)
        return Component.text()
            .append(previous)
            .append(Component.text(" ".repeat(leftSpaces)))
            .append(middle)
            .append(Component.text(" ".repeat(rightSpaces)))
            .append(next)
            .build()
    }

    private fun Component.clickable(action: TextAction?): Component = if (action == null) this else onClick(action)
}
