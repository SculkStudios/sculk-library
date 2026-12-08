@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation

import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrElse
import studio.sculk.item.ItemSpec
import studio.sculk.item.WrittenBook
import studio.sculk.item.item
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.requireSameOption
import studio.sculk.paper.service
import studio.sculk.text.Text

/**
 * Player-list entries: how a player is named and ordered in the tab list, and who sees them listed.
 * The header and footer stay with [Huds]' tab list surface. Every call may come from any thread and
 * runs on the thread that owns the player it changes.
 */
@SculkExperimental
public interface TabListEntries {
    /** Shows [target] as [name] in every viewer's tab list, or under their own name when null. */
    public fun name(target: Player, name: Component?)

    /**
     * Shows [target] as [name] in [viewer]'s tab list only, or as everyone sees them when null. Fails with
     * [SculkFailure.UnsupportedCapability] where it cannot: [PaperTabListEntries] has no per-viewer names,
     * `PacketTabListEntries` from `sculk-presentation-packets` does. A later [name] for [target] replaces it.
     */
    public fun name(viewer: Player, target: Player, name: Component?): SculkResult<Unit>

    /** Sorts [target] by [order] in every tab list: higher first, then by name. */
    public fun order(target: Player, order: Int)

    /** Lists or unlists [target] in [viewer]'s tab list; an unlisted player still has a skin and chat. Lasts while both are online. */
    public fun listed(viewer: Player, target: Player, listed: Boolean)
}

/**
 * The [TabListEntries] of [runtime]'s plugin, through Paper's own player-list API on every anchor
 * from 1.21.4: made on the first call, the same instance on every later one.
 */
@SculkExperimental
public fun TabListEntries(runtime: PaperRuntime): TabListEntries =
    runtime.service(PaperTabListEntries::class) { PaperTabListEntries(runtime.ownerTasks) }

internal class PaperTabListEntries(private val tasks: OwnerTasks) : TabListEntries {
    override fun name(target: Player, name: Component?) {
        tasks.onEntity(target) { target.playerListName(name) }
    }

    override fun name(viewer: Player, target: Player, name: Component?): SculkResult<Unit> =
        SculkFailure.UnsupportedCapability("Per-viewer tab list names", "Paper has no API for them; use PacketTabListEntries")

    override fun order(target: Player, order: Int) {
        tasks.onEntity(target) { target.playerListOrder = order }
    }

    override fun listed(viewer: Player, target: Player, listed: Boolean) {
        tasks.onEntity(viewer) { if (listed) viewer.listPlayer(target) else viewer.unlistPlayer(target) }
    }
}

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

/** The frame of a toast, and the sound it plays, as for an advancement of that kind. */
@SculkExperimental
public enum class ToastKind {
    TASK,
    GOAL,
    CHALLENGE,
}

/**
 * Toasts in the corner of a player's screen. Paper has no toast API, so the implementation is
 * `PacketToasts` from `sculk-presentation-packets` (ADR-0056).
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
