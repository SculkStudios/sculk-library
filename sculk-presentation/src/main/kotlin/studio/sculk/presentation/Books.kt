@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation

import org.bukkit.Material
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrElse
import studio.sculk.item.WrittenBook
import studio.sculk.item.item
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.requireSameOption
import studio.sculk.paper.service
import studio.sculk.text.Text

/**
 * Opens a written book on a player's screen without giving them the book. Pages are MiniMessage
 * templates, rendered with the values given as unparsed placeholders.
 */
@SculkExperimental
public interface Books {
    /**
     * Shows [player] the book [title] with [pages] rendered against [values], on their thread; the
     * player holds no item. Fails with [SculkFailure.InvalidInput] when the rendered book breaks one of
     * [WrittenBook]'s limits, so a book built from values cannot kick its reader.
     */
    public fun show(player: Player, title: String, pages: List<String>, values: Map<String, Any?> = emptyMap()): SculkResult<Unit>
}

/**
 * The [Books] of [runtime]'s plugin, through Paper's `openBook` on every anchor from 1.21.4: made on
 * the first call, the same instance on every later one. Pages render with [text], `Text.DEFAULT` unless
 * the first call gave one; a later call naming a different one throws [IllegalStateException].
 */
@SculkExperimental
public fun Books(runtime: PaperRuntime, text: Text? = null): Books {
    val books = runtime.service(PaperBooks::class) { PaperBooks(runtime.ownerTasks, text ?: Text.DEFAULT) }
    requireSameOption("Books", "text", text, books.text)
    return books
}

internal class PaperBooks(private val tasks: OwnerTasks, internal val text: Text) : Books {
    override fun show(player: Player, title: String, pages: List<String>, values: Map<String, Any?>): SculkResult<Unit> {
        val book = book(text, title, pages, values).getOrElse { return it }
        val spec = item(Material.WRITTEN_BOOK) { writtenBook = book }
        tasks.onEntity(player) { player.openBook(spec.create(text)) }
        return SculkResult.ok()
    }
}

/** The book [title] and [pages] render to, or why it breaks a limit; the fake uses it too, so both refuse alike. */
internal fun book(text: Text, title: String, pages: List<String>, values: Map<String, Any?>): SculkResult<WrittenBook> {
    val resolver = text.placeholders(values)
    return try {
        SculkResult.success(WrittenBook(title, "", pages.map { text.render(it, resolver) }))
    } catch (refused: IllegalArgumentException) {
        SculkFailure.InvalidInput("book '$title'", "a book within the written book limits", refused.message.orEmpty())
    }
}
