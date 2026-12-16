@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.ItemStack
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.item.ItemSpec
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.text.Text

/** The shape of a menu's inventory. */
@SculkStable
public class MenuLayout private constructor(internal val kind: Kind, public val size: Int, public val columns: Int) {
    // Paper's InventoryType cannot initialise without a server, so a layout names its own kind.
    internal enum class Kind { CHEST, HOPPER, DISPENSER }

    override fun equals(other: Any?): Boolean = other is MenuLayout && other.kind == kind && other.size == size

    override fun hashCode(): Int = 31 * kind.hashCode() + size

    override fun toString(): String = "MenuLayout($kind, $size)"

    @SculkStable
    public companion object {
        /** A chest of [rows] rows of nine, one to six. */
        public fun chest(rows: Int): MenuLayout {
            require(rows in 1..6) { "a chest menu has 1 to 6 rows, not $rows" }
            return MenuLayout(Kind.CHEST, rows * 9, 9)
        }

        /** A hopper's five slots in a row. */
        public val HOPPER: MenuLayout = MenuLayout(Kind.HOPPER, 5, 5)

        /** A dispenser's three by three. */
        public val DISPENSER: MenuLayout = MenuLayout(Kind.DISPENSER, 9, 3)
    }
}

/** A click on a menu slot, handed to that slot's handler on the player's own thread. */
@SculkStable
public class MenuClick<S : Any> internal constructor(
    public val player: Player,
    public val state: S,
    public val slot: Int,
    public val click: ClickType,
    internal val control: MenuControl<S>,
) {
    /** Replaces the state with [transform] of it and redraws what changed. */
    public fun update(transform: (S) -> S) {
        control.update(transform)
    }

    /** Draws the menu again from the same state, rebuilding every item, for when something the render reads outside the state changed. */
    public fun refresh() {
        control.refresh()
    }

    /** Closes the menu after this click, as Paper requires inventories never close inside a click. */
    public fun close() {
        control.close()
    }

    /** Replaces this menu with [menu] at [state] after this click. */
    public fun <T : Any> show(menu: MenuSpec<T>, state: T) {
        control.show(menu, state)
    }

    /** Replaces this menu with the stateless [menu] after this click. */
    @SculkExperimental
    public fun show(menu: MenuSpec<Unit>) {
        control.show(menu, Unit)
    }

    /**
     * Starts [block] on the player's own thread, for work that suspends, such as loading from a database
     * or asking through a prompt: `launch { val gold = bank.balance(player); update { it.copy(gold = gold) } }`.
     * It starts at once, on the player's thread, and runs in the player's coroutine scope of their `Menus`: closing
     * this menu does not end it, so it may ask through `Menus.ask` and open the menu again; the player
     * leaving or the runtime closing cancels it. [update] and [close] reach this session from there, and do
     * nothing once it has closed. A failure is reported like any failed coroutine of the plugin.
     */
    @SculkExperimental
    public fun launch(block: suspend CoroutineScope.() -> Unit): Job = control.launch(block)

    /**
     * Starts [block] as [launch] does, unless work this player started with the same [key] is still running, in
     * which case it starts nothing and returns null: a purchase, a claim or a spin a second click must never repeat.
     * The guard belongs to the player across every menu of this `Menus`, so a click in the menu a purchase opened is
     * held back too, and it is taken before this returns, so two clicks in one tick never both start. Clicks without
     * a [key] share one guard per player.
     *
     * ```kotlin
     * slot(13, buyIcon) { launchExclusive { if (shop.buy(player, offer)) update { it.bought(offer) } } }
     * ```
     */
    @SculkExperimental
    public fun launchExclusive(key: Any = ExclusiveJobs.AnyClick, block: suspend CoroutineScope.() -> Unit): Job? =
        control.launchExclusive(key, block)

    /**
     * Replaces this menu with [menu] at [state] after this click, as [show] does, and remembers this menu at its
     * current state so [back] returns to it. The history belongs to the menus a push chain opens: closing the
     * menu, or showing one with [show], forgets it. Past 32 steps the oldest is forgotten.
     */
    @SculkExperimental
    public fun <T : Any> push(menu: MenuSpec<T>, state: T) {
        control.push(menu, state)
    }

    /** Pushes the stateless [menu]; see the overload with a state. */
    @SculkExperimental
    public fun push(menu: MenuSpec<Unit>) {
        control.push(menu, Unit)
    }

    /**
     * Reopens the menu this one was pushed from, at the state it had then, after this click; this menu can be
     * reached again with [forward]. False, and nothing happens, when there is nothing to go back to.
     */
    @SculkExperimental
    public fun back(): Boolean = control.back()

    /** Reopens the menu [back] left, at the state it had then; false when there is none. */
    @SculkExperimental
    public fun forward(): Boolean = control.forward()

    /** Whether [back] has a menu to return to. */
    @SculkExperimental
    public val canGoBack: Boolean get() = control.canGoBack

    /** Whether [forward] has a menu to return to. */
    @SculkExperimental
    public val canGoForward: Boolean get() = control.canGoForward

    /** Copies of what [input]'s slots hold now, in slot order, empty slots left out. */
    @SculkExperimental
    public fun items(input: MenuInput): List<ItemStack> = control.items(input)

    /**
     * Empties [input]'s slots and returns what they held, which from now on is the plugin's to keep or give
     * back: the way a sell or deposit button consumes what the player put in. A take after the menu closed
     * returns nothing, as the items already went back to the player.
     */
    @SculkExperimental
    public fun take(input: MenuInput): List<ItemStack> = control.take(input)
}

/** What a click handler can ask of its session; a tab's handlers get one scoped to that tab's state. */
internal interface MenuControl<S : Any> {
    fun update(transform: (S) -> S)

    fun refresh()

    /** Draws the current state again, writing only slots whose item changed. */
    fun redraw()

    fun close()

    fun <T : Any> show(menu: MenuSpec<T>, state: T)

    fun launch(block: suspend CoroutineScope.() -> Unit): Job

    fun launchExclusive(key: Any, block: suspend CoroutineScope.() -> Unit): Job?

    fun items(input: MenuInput): List<ItemStack>

    fun take(input: MenuInput): List<ItemStack>

    fun <T : Any> push(menu: MenuSpec<T>, state: T)

    fun back(): Boolean

    fun forward(): Boolean

    val canGoBack: Boolean

    val canGoForward: Boolean
}

/** A menu at a state that navigation can reopen. */
internal class Visit<S : Any>(val menu: MenuSpec<S>, val state: S) {
    fun reopen(control: MenuNavigation, history: MenuHistory) = control.openNext(menu, state, history)
}

/** What a session can open with a history: the one operation [Visit] needs. */
internal interface MenuNavigation {
    fun <T : Any> openNext(next: MenuSpec<T>, state: T, history: MenuHistory)
}

/** The menus behind and ahead of a session, oldest first; immutable, carried from one session to the next. */
internal class MenuHistory(val back: List<Visit<*>> = emptyList(), val forward: List<Visit<*>> = emptyList()) {
    fun pushed(from: Visit<*>): MenuHistory = MenuHistory((back + from).takeLast(DEPTH), emptyList())

    fun wentBack(from: Visit<*>): MenuHistory = MenuHistory(back.dropLast(1), (forward + from).takeLast(DEPTH))

    fun wentForward(from: Visit<*>): MenuHistory = MenuHistory((back + from).takeLast(DEPTH), forward.dropLast(1))

    companion object {
        const val DEPTH = 32
        val NONE = MenuHistory()
    }
}

/** A page of a list, see [MenuRender.paginate]. */
@SculkStable
public class Page(
    /** Which page this is, from zero. */
    public val number: Int,
    /** How many pages there are; at least one, even for an empty list. */
    public val count: Int,
) {
    /** Whether a page comes before this one. */
    public val hasPrevious: Boolean get() = number > 0

    /** Whether a page comes after this one. */
    public val hasNext: Boolean get() = number < count - 1

    override fun toString(): String = "Page(${number + 1} of $count)"
}

/** Marks the menu DSL so a nested block cannot reach an outer builder by accident. */
@SculkStable
@DslMarker
public annotation class MenuDsl

/** One render of a menu: what each slot shows and does for one state. */
@SculkStable
@MenuDsl
public class MenuRender<S : Any> internal constructor(
    public val layout: MenuLayout,
    internal val viewer: Player? = null,
    pattern: MenuPattern? = null,
) {
    /** This menu's slots by region and by the symbols of its pattern. */
    @SculkExperimental
    public val slots: Slots = Slots(layout, pattern)

    // Sized for every slot: a render runs every tick in a ticking menu, and growing these maps was most of its allocation.
    internal val icons: LinkedHashMap<Int, ItemSpec> = LinkedHashMap.newLinkedHashMap(layout.size)
    internal val handlers: HashMap<Int, MenuClick<S>.() -> Unit> = HashMap.newHashMap(layout.size)

    // What a slot stands for, such as a scrolled entry or a tab's content: a click on a slot whose key a
    // redraw changed in this tick runs nothing, as the client sent it before it could see the change.
    internal val keys = hashMapOf<Int, Any>()

    // Slots an enclosing menu draws, such as a tab bar: refused to slot, skipped by fill and border.
    internal var reserved: Set<Int> = emptySet()

    // Input slots show what the player put in, so a render never draws there.
    internal var inputs: Set<Int> = emptySet()

    // Set once the session has drawn this render and kept its maps; a handler captured here must not change them.
    internal var drawn = false

    // The session's navigation, which decides whether back and forward buttons show.
    internal var history: MenuHistory = MenuHistory.NONE

    /**
     * The ticks the menu has ticked through since it opened, advanced by its interval each time a menu that
     * [MenuBuilder.tickEvery] ticks draws again; zero for one that does not.
     */
    @SculkExperimental
    public var ticks: Long = 0
        internal set

    /**
     * The slots a click acts on in this render, in slot order, with what each shows: what a Bedrock form offers
     * as its buttons. Read it after drawing, such as in a test or a surface of your own.
     */
    @SculkExperimental
    public fun buttons(): List<MenuButton> = handlers.keys.sorted().mapNotNull { slot -> icons[slot]?.let { MenuButton(slot, it) } }

    /** The slot at [row] and [column], both from zero. */
    public fun at(row: Int, column: Int): Int {
        require(column in 0 until layout.columns && row in 0 until layout.size / layout.columns) { "($row, $column) is outside $layout" }
        return row * layout.columns + column
    }

    /** Shows [item] in [slot]; [onClick] runs when the player clicks it. */
    public fun slot(slot: Int, item: ItemSpec, onClick: (MenuClick<S>.() -> Unit)? = null) {
        check(!drawn) { "this render is already drawn; change what the menu shows with update or refresh" }
        require(slot in 0 until layout.size) { "slot $slot is outside $layout" }
        require(slot !in reserved) { "slot $slot holds a tab button" }
        require(slot !in inputs) { "slot $slot is an input slot; it shows what the player put in" }
        icons[slot] = item
        keys.remove(slot)
        if (onClick != null) handlers[slot] = onClick else handlers.remove(slot)
    }

    /** Shows [item] in each of [slots], such as `slots.marked('x')` or `slots.row(0)`; [onClick] runs when the player clicks one. */
    @SculkExperimental
    public fun slot(slots: Iterable<Int>, item: ItemSpec, onClick: (MenuClick<S>.() -> Unit)? = null) {
        slots.forEach { slot(it, item, onClick) }
    }

    internal fun keyed(slot: Int, item: ItemSpec, key: Any, onClick: (MenuClick<S>.() -> Unit)?) {
        slot(slot, item, onClick)
        keys[slot] = key
    }

    /** Shows [item] in [slot] while the menu was pushed from another, and a click goes back to it; see [MenuClick.push]. */
    @SculkExperimental
    public fun backButton(slot: Int, item: ItemSpec) {
        if (history.back.isNotEmpty()) slot(slot, item) { back() }
    }

    /** Shows [item] in [slot] while a menu [MenuClick.back] left can be reached again, and a click goes forward to it. */
    @SculkExperimental
    public fun forwardButton(slot: Int, item: ItemSpec) {
        if (history.forward.isNotEmpty()) slot(slot, item) { forward() }
    }

    /**
     * Shows [frames] in [slot] in turn, each for [everyTicks] ticks, as the menu's [ticks] advance; declare
     * [MenuBuilder.tickEvery] so they do. [onClick] runs whichever frame is shown.
     */
    @SculkExperimental
    public fun animate(slot: Int, frames: List<ItemSpec>, everyTicks: Int = 1, onClick: (MenuClick<S>.() -> Unit)? = null) {
        require(frames.isNotEmpty()) { "an animation needs at least one frame" }
        require(everyTicks >= 1) { "a frame lasts at least one tick, not $everyTicks" }
        slot(slot, frames[((ticks / everyTicks) % frames.size).toInt()], onClick)
    }

    /** Shows [item] in every slot nothing else fills, whenever it is called. */
    public fun fill(item: ItemSpec) {
        (0 until layout.size).filter { it !in icons && it !in reserved && it !in inputs }.forEach { slot(it, item) }
    }

    /** Shows [item] around the edge of a chest menu where nothing else is. */
    public fun border(item: ItemSpec) {
        val rows = layout.size / layout.columns
        (0 until layout.size).filter { slot ->
            val row = slot / layout.columns
            val column = slot % layout.columns
            val edge = row == 0 || row == rows - 1 || column == 0 || column == layout.columns - 1
            edge && slot !in icons && slot !in reserved && slot !in inputs
        }.forEach { slot(it, item) }
    }

    /**
     * Shows page [page] of [entries] in [slots], in order, and returns which page that is, clamped
     * to the pages that exist so a state left on a page that no longer exists shows the last one.
     */
    public fun <T> paginate(
        slots: List<Int>,
        entries: List<T>,
        page: Int,
        icon: (T) -> ItemSpec,
        onClick: (MenuClick<S>.(T) -> Unit)? = null,
    ): Page {
        require(slots.isNotEmpty()) { "paginate needs at least one slot" }
        val count = maxOf(1, (entries.size + slots.size - 1) / slots.size)
        val shown = page.coerceIn(0, count - 1)
        val from = shown * slots.size
        entries.subList(from, minOf(from + slots.size, entries.size)).forEachIndexed { index, entry ->
            slot(slots[index], icon(entry), onClick?.let { handler -> { handler(entry) } })
        }
        return Page(shown, count)
    }

    /**
     * Shows [previousIcon] in [previousSlot] while [page] has a page before it and [nextIcon] in
     * [nextSlot] while it has one after; a click runs [turn] with the number of the page to show.
     *
     * ```kotlin
     * pager(page, previousSlot = 45, nextSlot = 53, previousArrow, nextArrow) { number -> update { it.copy(page = number) } }
     * ```
     */
    public fun pager(
        page: Page,
        previousSlot: Int,
        nextSlot: Int,
        previousIcon: ItemSpec,
        nextIcon: ItemSpec,
        turn: MenuClick<S>.(page: Int) -> Unit,
    ) {
        if (page.hasPrevious) slot(previousSlot, previousIcon) { turn(page.number - 1) }
        if (page.hasNext) slot(nextSlot, nextIcon) { turn(page.number + 1) }
    }

    /**
     * Shows [entries] in the rectangle of [rows] and [columns], scrolled [offset] lines along [direction], and
     * returns the scroll shown, clamped so a list that shrank shows its last lines. Vertical scrolling lays
     * entries out row by row and moves a row per line; horizontal lays them out column by column and moves a
     * column per line.
     *
     * [entries] is read on the player's thread at every draw and again at every click: a click runs [onClick]
     * with the entry its slot holds now, and only while that entry has the [key] and icon the player was shown;
     * otherwise it runs nothing and the menu redraws, so a list that changed never hands out a stale entry. A
     * click in the tick a redraw changed the slot's entry runs nothing either.
     */
    @SculkExperimental
    public fun <T> scroll(
        rows: IntRange,
        columns: IntRange,
        entries: () -> List<T>,
        offset: Int,
        icon: (T) -> ItemSpec,
        direction: ScrollDirection = ScrollDirection.VERTICAL,
        key: (T) -> Any? = { it },
        onClick: (MenuClick<S>.(T) -> Unit)? = null,
    ): Scroll {
        require(!rows.isEmpty() && !columns.isEmpty()) { "a scroll area needs at least one row and one column" }
        at(rows.first, columns.first)
        at(rows.last, columns.last)
        val area = ScrollArea(rows, columns, direction)
        val shown = entries()
        val scroll = area.scroll(shown.size, offset)
        area.cells(scroll.offset, shown.size).forEach { (cell, index) ->
            val entry = shown[index]
            val item = icon(entry)
            val entryKey = key(entry)
            val handler: (MenuClick<S>.() -> Unit)? = onClick?.let { handle ->
                {
                    // The list may have changed since this slot was drawn: only the entry it still shows is handed out.
                    val now = entries().getOrNull(index)
                    if (now != null && key(now) == entryKey && icon(now) == item) handle(now) else control.redraw()
                }
            }
            keyed(at(cell.first, cell.second), item, ScrollKey(entryKey), handler)
        }
        return scroll
    }

    /**
     * Shows [backIcon] in [backSlot] while [scroll] can move back and [forwardIcon] in [forwardSlot] while it can
     * move forward; a click runs [turn] with the offset [step] lines along, kept within the list. Vanilla clients
     * send no mouse wheel to an open inventory, so buttons are the way to scroll.
     *
     * ```kotlin
     * scrollButtons(scroll, backSlot = 8, forwardSlot = 53, upArrow, downArrow) { offset -> update { it.copy(offset = offset) } }
     * ```
     */
    @SculkExperimental
    public fun scrollButtons(
        scroll: Scroll,
        backSlot: Int,
        forwardSlot: Int,
        backIcon: ItemSpec,
        forwardIcon: ItemSpec,
        step: Int = 1,
        turn: MenuClick<S>.(offset: Int) -> Unit,
    ) {
        require(step > 0) { "a scroll step is at least one line, not $step" }
        if (scroll.canScrollBack) slot(backSlot, backIcon) { turn(maxOf(0, scroll.offset - step)) }
        if (scroll.canScrollForward) slot(forwardSlot, forwardIcon) { turn(minOf(scroll.max, scroll.offset + step)) }
    }
}

/** Which way a [MenuRender.scroll] area moves. */
@SculkExperimental
public enum class ScrollDirection {
    /** Entries fill rows left to right; a line is a row. */
    VERTICAL,

    /** Entries fill columns top to bottom; a line is a column. */
    HORIZONTAL,
}

/** The position a [MenuRender.scroll] area shows. */
@SculkExperimental
public class Scroll(
    /** How many lines are scrolled past, from zero. */
    public val offset: Int,
    /** The largest offset, at which the last line shows; zero when everything fits. */
    public val max: Int,
) {
    /** Whether lines come before the ones shown. */
    public val canScrollBack: Boolean get() = offset > 0

    /** Whether lines come after the ones shown. */
    public val canScrollForward: Boolean get() = offset < max

    override fun toString(): String = "Scroll($offset of $max)"
}

/** The key of a scrolled slot, kept apart from the keys other helpers give. */
internal data class ScrollKey(val key: Any?)

/** A scroll area's geometry: which entry each cell holds at an offset. */
internal class ScrollArea(private val rows: IntRange, private val columns: IntRange, private val direction: ScrollDirection) {
    private val height = rows.last - rows.first + 1
    private val width = columns.last - columns.first + 1

    // Entries per line, and lines the area shows at once.
    private val across = if (direction == ScrollDirection.VERTICAL) width else height
    private val visible = if (direction == ScrollDirection.VERTICAL) height else width

    fun scroll(size: Int, offset: Int): Scroll {
        val lines = (size + across - 1) / across
        val max = maxOf(0, lines - visible)
        return Scroll(offset.coerceIn(0, max), max)
    }

    /** Each cell, as (row, column), that shows an entry at [offset], with that entry's index. */
    fun cells(offset: Int, size: Int): List<Pair<Pair<Int, Int>, Int>> = buildList {
        for (line in 0 until visible) {
            for (position in 0 until across) {
                val index = (offset + line) * across + position
                if (index >= size) return@buildList
                val cell = if (direction == ScrollDirection.VERTICAL) {
                    rows.first + line to columns.first + position
                } else {
                    rows.first + position to columns.first + line
                }
                add(cell to index)
            }
        }
    }
}

/**
 * A menu as a function of its state [S]: the title and every slot are drawn from the state, and a
 * click changes the state rather than an item. Each [MenuSession] redraws only the slots whose item
 * spec changed, and a menu is locked: nothing enters or leaves it except through its handlers.
 *
 * ```kotlin
 * data class ShopState(val page: Int = 0)
 *
 * val shop = menu<ShopState>(MenuLayout.chest(6)) {
 *     title("<primary>Shop, page <page>") { state -> mapOf("page" to state.page + 1) }
 *     render { state ->
 *         val page = paginate(slots = offerSlots, entries = offers, page = state.page, icon = { it.icon }) { offer ->
 *             buy(player, offer)
 *         }
 *         pager(page, previousSlot = 45, nextSlot = 53, previousArrow, nextArrow) { number -> update { it.copy(page = number) } }
 *     }
 * }
 * menus.show(player, shop, ShopState())
 * ```
 */
@SculkStable
public class MenuSpec<S : Any> internal constructor(
    public val layout: MenuLayout,
    internal val title: (S) -> MenuTitle,
    internal val render: MenuRender<S>.(S) -> Unit,
    internal val text: Text,
    internal val placeholders: ((Player) -> TagResolver)?,
    /** Whether the player may use their own inventory while the menu is open; it never reaches the menu either way. */
    public val allowPlayerInventory: Boolean,
    internal val onClose: ((S, Player) -> Unit)?,
    private val pattern: MenuPattern? = null,
    private val ingredients: Map<Char, Ingredient<S>> = emptyMap(),
    internal val inputs: List<MenuInput> = emptyList(),
    internal val inputChanges: Map<MenuInput, MenuClick<S>.() -> Unit> = emptyMap(),
    internal val tickInterval: (S) -> Int = { 0 },
    internal val watching: PlaceholderRegistry? = null,
    internal val layoutOf: ((S) -> MenuLayout)? = null,
    internal val onTick: (MenuTick<S>.() -> Unit)? = null,
    internal val onLeave: ((S, Player, MenuLeaveReason) -> Unit)? = null,
    internal val formBody: ((S) -> MenuTitle)? = null,
) {
    /** Each input slot's input. */
    internal val inputSlots: Map<Int, MenuInput> = inputs.flatMap { input -> input.slots.map { it to input } }.toMap()

    /** The layout [state] is drawn in: [layout] unless the menu declared one that follows its state. */
    internal fun layoutFor(state: S): MenuLayout = layoutOf?.invoke(state) ?: layout

    /** How many ticks pass before [state] draws again; zero while it does not tick. */
    internal fun intervalFor(state: S): Int {
        val interval = tickInterval(state)
        require(interval in 0..MAX_TICK_INTERVAL) { "a menu ticks every 0 to $MAX_TICK_INTERVAL ticks, not $interval" }
        return interval
    }

    internal fun draw(state: S, viewer: Player? = null, history: MenuHistory = MenuHistory.NONE, ticks: Long = 0): MenuRender<S> =
        MenuRender<S>(
            layoutFor(state),
            viewer,
            pattern,
        ).apply {
            inputs = inputSlots.keys
            this.history = history
            this.ticks = ticks
            ingredients.forEach { (symbol, ingredient) -> slot(slots.marked(symbol), ingredient.item, ingredient.onClick) }
            render(state)
        }
}

/** Builds a [MenuSpec]; see [menu]. */
@SculkStable
@MenuDsl
public class MenuBuilder<S : Any> internal constructor(private val layout: MenuLayout) {
    private var title: (S) -> MenuTitle = { MenuTitle("") }
    private var render: MenuRender<S>.(S) -> Unit = {}
    private var placeholders: ((Player) -> TagResolver)? = null
    private var onClose: ((S, Player) -> Unit)? = null
    private var pattern: MenuPattern? = null
    private val ingredients = linkedMapOf<Char, Ingredient<S>>()
    private val inputs = mutableListOf<MenuInput>()
    private val inputChanges = linkedMapOf<MenuInput, MenuClick<S>.() -> Unit>()
    private var tickInterval: (S) -> Int = { 0 }
    private var watching: PlaceholderRegistry? = null
    private var layoutOf: ((S) -> MenuLayout)? = null
    private var onTick: (MenuTick<S>.() -> Unit)? = null
    private var onLeave: ((S, Player, MenuLeaveReason) -> Unit)? = null
    private var formBody: ((S) -> MenuTitle)? = null

    /** Renders titles and item names; set it to use a theme. */
    public var text: Text = Text.DEFAULT

    /** Whether the player may use their own inventory while the menu is open; nothing reaches the menu either way. */
    public var allowPlayerInventory: Boolean = false

    /** A fixed title, a MiniMessage template. */
    public fun title(template: String) {
        title = { MenuTitle(template) }
    }

    /**
     * A title whose [template] stays fixed and takes [values] from the state as placeholders:
     * `title("<primary>Page <page>") { state -> mapOf("page" to state.page + 1) }`. Values are never parsed
     * as markup, so a player's name is safe here. A change of value reopens the menu, as Paper cannot
     * retitle an open inventory.
     */
    @SculkExperimental
    public fun title(template: String, values: (S) -> Map<String, Any?>) {
        title = { state -> MenuTitle(template, values(state)) }
    }

    /**
     * A title template drawn from the state. Prefer the overload with values for anything that is not
     * itself a template: text put into this string is parsed as MiniMessage.
     */
    public fun title(draw: (S) -> String) {
        title = { state -> MenuTitle(draw(state)) }
    }

    /** Draws the slots for a state. Runs on the player's thread each time the state changes. */
    public fun render(draw: MenuRender<S>.(S) -> Unit) {
        render = draw
    }

    /**
     * Placeholders for this player's titles and items, from `sculk-placeholders` or any resolver. A title's or an
     * item's own value wins over one of the same name.
     */
    public fun placeholders(resolver: (Player) -> TagResolver) {
        placeholders = resolver
    }

    /**
     * Placeholders from [registry] in this player's titles and items, redrawn when a value the menu shows changes:
     * an item or title that showed `<balance>` is rebuilt when `balance` is invalidated for this player or for
     * everyone, and nothing is rebuilt for a placeholder the menu does not show. The menu's other items keep what
     * they showed; [MenuSession.refresh] rebuilds them all.
     */
    @SculkExperimental
    public fun placeholders(registry: PlaceholderRegistry) {
        placeholders = { player -> registry.resolver(player) }
        watching = registry
    }

    /**
     * Draws the menu again every [ticks] ticks while it is open, on the player's thread, with [MenuRender.ticks]
     * advanced: for [MenuRender.animate] frames, a countdown, or a value read outside the state. Only slots whose
     * item changed are written.
     */
    @SculkExperimental
    public fun tickEvery(ticks: Int) {
        require(ticks in 1..MAX_TICK_INTERVAL) { "a menu ticks every 1 to $MAX_TICK_INTERVAL ticks, not $ticks" }
        tickInterval = { ticks }
    }

    /**
     * Draws the menu again every [ticks] of the state ticks, as [tickEvery] with a number does, and not at all while
     * it is zero: `tickEvery { state -> if (state.spinning) 1 else 20 }`. Asked on the player's thread after every
     * draw; a new interval starts counting from that draw. The ticks are 0 to one hour; another number throws
     * [IllegalArgumentException] from the draw.
     */
    @SculkExperimental
    public fun tickEvery(ticks: (state: S) -> Int) {
        tickInterval = ticks
    }

    /**
     * Runs [action] once each time a ticking menu ticks, on the player's thread, before it draws again: the place for
     * side effects a render must not have, such as a sound as a reel turns, as a render can run more than once a tick.
     * An `update` there is drawn by that tick's draw. A failure is logged and the menu keeps ticking.
     */
    @SculkExperimental
    public fun onTick(action: MenuTick<S>.() -> Unit) {
        onTick = action
    }

    /**
     * A title whose template, like its [values], follows the state: `title({ it.screen.title }) { it.titleValues }`.
     * The template is trusted, as every title's is; the values are never parsed as markup. A change of either
     * reopens the menu, as Paper cannot retitle an open inventory.
     */
    @SculkExperimental
    public fun title(template: (state: S) -> String, values: (state: S) -> Map<String, Any?>) {
        title = { state -> MenuTitle(template(state), values(state)) }
    }

    /**
     * The layout each state is drawn in, in place of the one [menu] was given, such as a chest whose height follows
     * a list: `layout { state -> MenuLayout.chest(state.rows) }`. A change reopens the menu in the new layout, keeping
     * the session, its ticks and its history. A menu whose layout follows its state has no pattern and no inputs:
     * declaring either with it throws [IllegalArgumentException] when the menu is built.
     */
    @SculkExperimental
    public fun layout(draw: (state: S) -> MenuLayout) {
        layoutOf = draw
    }

    /**
     * The text a Bedrock form shows above the buttons when this menu is shown as one, a trusted [template] with
     * [values] from the state, never parsed as markup: a balance, a cooldown, what the chest menu says in lore.
     */
    @SculkExperimental
    public fun formBody(template: String, values: (state: S) -> Map<String, Any?> = { emptyMap() }) {
        formBody = { state -> MenuTitle(template, values(state)) }
    }

    /** Runs when the player closes the menu or leaves, on the player's thread. */
    public fun onClose(action: (state: S, player: Player) -> Unit) {
        onClose = action
    }

    /**
     * Runs [action] exactly once for every session `Menus.show` returned, however it ends, with the state it ended
     * at and why: [MenuLeaveReason.CLOSED] when the player or a handler closed it (or it never opened),
     * [MenuLeaveReason.REPLACED] when another menu or inventory took its place, such as through `show`, `push` or
     * `back`, [MenuLeaveReason.LEFT] when the player left, and [MenuLeaveReason.SHUT_DOWN] when the runtime closed.
     * A reopen for a new title or layout is not an end. Runs on the player's thread, after [onClose]; when the runtime
     * closes and the platform refuses that thread, it runs on the closing thread instead. A failure is logged.
     *
     * A session that never opened ends too, without [onClose]: [MenuLeaveReason.CLOSED] when another plugin refused
     * the view or opening it threw, [MenuLeaveReason.LEFT] when the player left before it could open, on the thread
     * that retired the player's tasks, and [MenuLeaveReason.SHUT_DOWN] when the platform refused the hop to the
     * player or the runtime is closing.
     *
     * For [MenuLeaveReason.SHUT_DOWN] it runs before the plugin's scope closes, so it may change player data, and hand
     * work that suspends to the scope's `onClose`, which the shutdown waits for. Launched work is refused with
     * [IllegalStateException] and no menu opens. Only a runtime closed from another thread while the server runs does
     * not wait: there it runs on the player's next tick.
     */
    @SculkExperimental
    public fun onLeave(action: (state: S, player: Player, reason: MenuLeaveReason) -> Unit) {
        onLeave = action
    }

    /**
     * Lays the menu out as [rows]: one string per row, one symbol per slot, with spaces between symbols
     * ignored, so `"# # # # # # # # #"` and `"#########"` are the same row. Each symbol names the slots it
     * marks, which [ingredient] fills and `slots.marked(symbol)` reads in a render. Throws
     * [IllegalArgumentException] when the rows do not match the layout.
     */
    @SculkExperimental
    public fun pattern(vararg rows: String) {
        pattern = MenuPattern.parse(layout, rows.toList())
    }

    /**
     * Shows [item] in every slot [symbol] marks in the [pattern], in every render and before [render] draws,
     * which may draw over it; [onClick] runs when the player clicks one.
     */
    @SculkExperimental
    public fun ingredient(symbol: Char, item: ItemSpec, onClick: (MenuClick<S>.() -> Unit)? = null) {
        ingredients[symbol] = Ingredient(item, onClick)
    }

    /**
     * Declares [slots] as an input the player may put items into, and returns it for [MenuClick.items] and
     * [MenuClick.take]. A slot takes an item only when [accepts] is true for it, and at most [max] of it
     * (lowered to the item's own stack size); [onChange] runs on the player's thread after each move that
     * changed what the slots hold, as a button's handler does. A render never draws in an input slot, and a
     * menu with inputs lets the player use their own inventory whatever [allowPlayerInventory] says. What the
     * slots still hold goes back to the player when the menu closes; see [MenuInput].
     *
     * ```kotlin
     * val offered = input(listOf(11, 12, 13), accepts = { it.type == Material.EMERALD }) {
     *     update { it.copy(total = items(offered).sumOf { stack -> stack.amount }) }
     * }
     * ```
     *
     * Throws [IllegalArgumentException] for a slot outside the layout, a slot another input declared, or a
     * [max] outside 1 to 99.
     */
    @SculkExperimental
    public fun input(
        slots: Iterable<Int>,
        accepts: (ItemStack) -> Boolean = { true },
        max: Int = 64,
        onChange: (MenuClick<S>.() -> Unit)? = null,
    ): MenuInput {
        val list = slots.toList()
        require(list.isNotEmpty()) { "an input needs at least one slot" }
        require(max in 1..99) { "an input slot holds 1 to 99 items, not $max" }
        val taken = inputs.flatMap { it.slots }.toSet()
        list.forEach { slot ->
            require(slot in 0 until layout.size) { "input slot $slot is outside $layout" }
            require(slot !in taken) { "slot $slot is already an input slot" }
        }
        require(list.toSet().size == list.size) { "input slots repeat: $list" }
        val input = MenuInput(list, max, accepts)
        inputs += input
        onChange?.let { inputChanges[input] = it }
        return input
    }

    /** Declares the one [slot] as an input; see the overload taking slots. */
    @SculkExperimental
    public fun input(
        slot: Int,
        accepts: (ItemStack) -> Boolean = { true },
        max: Int = 64,
        onChange: (MenuClick<S>.() -> Unit)? = null,
    ): MenuInput = input(listOf(slot), accepts, max, onChange)

    /**
     * Declares the slots [symbol] marks in the [pattern] as an input; see the overload taking slots. Throws
     * [IllegalArgumentException] when no pattern was declared before it or the pattern has no [symbol].
     */
    @SculkExperimental
    public fun input(
        symbol: Char,
        accepts: (ItemStack) -> Boolean = { true },
        max: Int = 64,
        onChange: (MenuClick<S>.() -> Unit)? = null,
    ): MenuInput {
        val shape = requireNotNull(pattern) { "input('$symbol') needs a pattern; declare it first with pattern(...)" }
        return input(requireNotNull(shape.slots[symbol]) { "the pattern has no '$symbol'" }, accepts, max, onChange)
    }

    internal fun build(): MenuSpec<S> {
        val shape = pattern
        require(ingredients.isEmpty() || shape != null) { "an ingredient needs a pattern; declare one with pattern(...)" }
        ingredients.keys.forEach { symbol -> require(shape?.slots?.containsKey(symbol) == true) { "the pattern has no '$symbol'" } }
        val inputSlots = inputs.flatMap { it.slots }.toSet()
        ingredients.keys.forEach { symbol ->
            require(shape?.slots?.get(symbol).orEmpty().none { it in inputSlots }) { "ingredient '$symbol' marks an input slot" }
        }
        require(layoutOf == null || (shape == null && inputs.isEmpty())) {
            "a menu whose layout follows its state cannot have a pattern or inputs, as their slots belong to one layout"
        }
        return MenuSpec(
            layout,
            title,
            render,
            text,
            placeholders,
            allowPlayerInventory,
            onClose,
            shape,
            ingredients.toMap(),
            inputs.toList(),
            inputChanges.toMap(),
            tickInterval,
            watching,
            layoutOf,
            onTick,
            onLeave,
            formBody,
        )
    }
}

// The longest interval a menu ticks at: an hour of ticks.
internal const val MAX_TICK_INTERVAL = 20 * 60 * 60

/** Declares a menu whose renders take a state of type [S], named at the call: `menu<Shop>(layout) { ... }`. See [MenuSpec]. */
@SculkStable
public fun <S : Any> menu(layout: MenuLayout, build: MenuBuilder<S>.() -> Unit): MenuSpec<S> = MenuBuilder<S>(layout).apply(build).build()

/**
 * Declares a menu without state, for one whose buttons only act, such as a hub of links: its renders take
 * [Unit], and `Menus.show(player, menu)` shows it.
 */
@SculkExperimental
@JvmName("statelessMenu")
public fun menu(layout: MenuLayout, build: MenuBuilder<Unit>.() -> Unit): MenuSpec<Unit> = MenuBuilder<Unit>(layout).apply(build).build()

/** The slots to write to go from [before] to [after]: changed or new items, and null for slots to empty. */
internal fun diff(before: Map<Int, ItemSpec>, after: Map<Int, ItemSpec>): Map<Int, ItemSpec?> = buildMap {
    after.forEach { (slot, item) -> if (before[slot] != item) put(slot, item) }
    for (slot in before.keys) if (slot !in after) put(slot, null)
}

/** A menu title: a template and the values it shows, equal when both are, so a change can be seen. */
internal data class MenuTitle(val template: String, val values: Map<String, Any?> = emptyMap())

/** Renders [template] with [values], which win over [outside]: the last resolver that has a tag answers it. */
@OptIn(SculkExperimental::class)
internal fun Text.renderOwn(template: String, values: Map<String, Any?>, outside: TagResolver): Component =
    render(template, TagResolver.resolver(outside, placeholders(values)))
