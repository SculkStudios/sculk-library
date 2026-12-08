package studio.sculk.inventory.testing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import studio.sculk.annotation.SculkExperimental
import studio.sculk.inventory.MenuClick
import studio.sculk.inventory.MenuControl
import studio.sculk.inventory.MenuRender
import studio.sculk.inventory.MenuSpec
import studio.sculk.item.ItemSpec

/**
 * One [MenuSpec] open for [player] at a state, without a server, for tests of what a menu shows and
 * what its buttons do: [click] runs a slot's handler as a real click would, and [snapshot] draws the
 * menu as text for a golden test.
 *
 * ```kotlin
 * val shop = FakeMenu(shopMenu, ShopState(), player)
 * shop.click(53)
 * assertEquals(1, shop.state.page)
 * ```
 *
 * It renders [ItemSpec]s, never item stacks, so it needs no server; [player] is only handed to handlers.
 * A handler's failure is thrown from [click] rather than logged. It has no clock, so the real menu's
 * refusal of a click on a slot redrawn in the same tick is not modelled. It refuses what it cannot run:
 * `launch` throws [UnsupportedOperationException], as suspending work needs the player's thread; test
 * that work on its own. Not thread-safe; drive it from the test's thread.
 */
@SculkExperimental
public class FakeMenu<S : Any>(public val spec: MenuSpec<S>, state: S, public val player: Player) {
    /** The state the menu shows now. */
    public var state: S = state
        private set

    /** Whether the menu is still open: false once a handler closed it or opened another. */
    public var isOpen: Boolean = true
        private set

    /** How often a handler asked for a [MenuClick.refresh]. */
    public var refreshes: Int = 0
        private set

    /** The menu a handler opened in place of this one, with its state; null while none was. */
    public var opened: Opened? = null
        private set

    private var render: MenuRender<S> = spec.draw(state, player)
    private val control = Control()

    /** What each slot shows, by slot. */
    public val items: Map<Int, ItemSpec> get() = render.icons.toMap()

    /** The slots a click does something on, in order. */
    public val buttons: List<Int> get() = render.handlers.keys.sorted()

    /** The title's template as the state draws it; its values are in [titleValues]. */
    public val title: String get() = spec.title(state).template

    /** The values the title shows as placeholders, never parsed as markup. */
    public val titleValues: Map<String, Any?> get() = spec.title(state).values

    /**
     * Clicks [slot] with [type] and runs its handler, as the player clicking it would; false when the
     * slot has no handler. Throws [IllegalStateException] once the menu has closed.
     */
    public fun click(slot: Int, type: ClickType = ClickType.LEFT): Boolean {
        check(isOpen) { "the menu has closed" }
        require(slot in 0 until spec.layout.size) { "slot $slot is outside ${spec.layout}" }
        val handler = render.handlers[slot] ?: return false
        MenuClick(player, state, slot, type, control).handler()
        return true
    }

    /** Closes the menu as the player pressing Escape would, running its close handler. */
    public fun close() {
        control.close()
    }

    /**
     * The menu a handler opened, which must be [menu], open at the state it was given, to test the next
     * step. Throws [IllegalStateException] when no menu or another one was opened.
     */
    public fun <T : Any> next(menu: MenuSpec<T>): FakeMenu<T> {
        val next = checkNotNull(opened) { "no menu was opened" }
        check(next.spec === menu) { "another menu was opened" }
        @Suppress("UNCHECKED_CAST")
        return FakeMenu(menu, next.state as T, player)
    }

    /**
     * The menu as text, for a golden test: the title, then one line per row with a letter per item
     * and `.` for an empty slot, then what each letter shows and the slots a click acts on. Equal
     * items share a letter, given in the order they first appear.
     */
    public fun snapshot(): String = buildString {
        val icons = render.icons
        val letters = LinkedHashMap<ItemSpec, Char>()
        for (slot in 0 until spec.layout.size) {
            icons[slot]?.let { item -> letters.getOrPut(item) { LETTERS[letters.size % LETTERS.length] } }
        }
        append("title: ").append(title)
        if (titleValues.isNotEmpty()) append(' ').append(titleValues)
        append('\n')
        for (row in 0 until spec.layout.size / spec.layout.columns) {
            val line = (0 until spec.layout.columns).map { column ->
                icons[row * spec.layout.columns + column]?.let(letters::getValue) ?: '.'
            }
            append(line.joinToString(" ")).append('\n')
        }
        letters.forEach { (item, letter) -> append(letter).append(": ").append(item).append('\n') }
        append("buttons: ").append(buttons.joinToString(", "))
    }

    override fun toString(): String = "FakeMenu(${spec.layout}, $state, open=$isOpen)"

    /** A menu a handler opened, at [state]. */
    @SculkExperimental
    public class Opened internal constructor(public val spec: MenuSpec<*>, public val state: Any) {
        override fun toString(): String = "Opened(${spec.layout}, $state)"
    }

    private inner class Control : MenuControl<S> {
        override fun update(transform: (S) -> S) {
            if (!isOpen) return
            state = transform(state)
            render = spec.draw(state, player)
        }

        override fun refresh() {
            if (!isOpen) return
            refreshes++
            render = spec.draw(state, player)
        }

        override fun redraw() {
            if (isOpen) render = spec.draw(state, player)
        }

        override fun close() {
            if (!isOpen) return
            isOpen = false
            spec.onClose?.invoke(state, player)
        }

        override fun <T : Any> open(menu: MenuSpec<T>, state: T) {
            if (!isOpen) return
            close()
            opened = Opened(menu, state)
        }

        override fun launch(block: suspend CoroutineScope.() -> Unit): Job =
            throw UnsupportedOperationException("FakeMenu runs no coroutines; test the suspending work on its own")
    }

    private companion object {
        const val LETTERS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    }
}
