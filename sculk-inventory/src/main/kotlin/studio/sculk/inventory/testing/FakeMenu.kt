package studio.sculk.inventory.testing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.ItemStack
import studio.sculk.annotation.SculkExperimental
import studio.sculk.inventory.ExclusiveJobs
import studio.sculk.inventory.InputMoves
import studio.sculk.inventory.MenuClick
import studio.sculk.inventory.MenuControl
import studio.sculk.inventory.MenuHistory
import studio.sculk.inventory.MenuInput
import studio.sculk.inventory.MenuLayout
import studio.sculk.inventory.MenuLeaveReason
import studio.sculk.inventory.MenuNavigation
import studio.sculk.inventory.MenuRender
import studio.sculk.inventory.MenuSpec
import studio.sculk.inventory.MenuTick
import studio.sculk.inventory.PlayerStacks
import studio.sculk.inventory.Visit
import studio.sculk.item.ItemSpec

/**
 * One [MenuSpec] open for [player] at a state, without a server, for tests of what a menu shows and
 * what its buttons do: [click] runs a slot's handler as a real click would, and [snapshot] draws the
 * menu as text for a golden test. `FakePlayer` in `sculk-testkit-paper` is a player to hand it.
 *
 * ```kotlin
 * val shop = FakeMenu(shopMenu, ShopState(), FakePlayer("Steve").player, scope = this) // inside runTest
 * shop.click(53)
 * advanceUntilIdle()
 * assertEquals(1, shop.state.page)
 * ```
 *
 * Work a handler starts with `launch` or `launchExclusive` runs on [scope], which a test supplies, such as
 * `runTest`'s own; without one, `launch` throws [UnsupportedOperationException]. That work and the guard of
 * `launchExclusive` belong to the player across this menu and every menu [next] hands over, as on a server: a menu
 * closing or replaced leaves it running, and [leave] with [MenuLeaveReason.LEFT] or [MenuLeaveReason.SHUT_DOWN]
 * cancels it once the handlers ran. From [MenuLeaveReason.SHUT_DOWN] on, launching throws [IllegalStateException].
 *
 * Input slots are modelled: [put] places a stack as the player would from their cursor, checked against the
 * input's `accepts` and cap, [inputs] shows what they hold, and closing hands it all to [returned]. Those
 * calls need real item stacks, so a test using them needs a server or a mock of one.
 *
 * It renders [ItemSpec]s, never item stacks, so it needs no server; [player] is only handed to handlers.
 * A handler's failure is thrown from [click] rather than logged. Ticks pass only through [tick]; the real menu's
 * refusal of a click on a slot redrawn in the same tick is not modelled. Not thread-safe; drive it from the test's
 * thread, and let the work [scope] runs reach it on that thread too, as `runTest` does.
 */
@SculkExperimental
public class FakeMenu<S : Any>(
    public val spec: MenuSpec<S>,
    state: S,
    public val player: Player,
    /** Where work a handler launches runs; null refuses it. */
    public val scope: CoroutineScope? = null,
) {
    /** The state the menu shows now. */
    public var state: S = state
        private set

    /** Whether the menu is still open: false once a handler closed it or opened another. */
    public var isOpen: Boolean = true
        private set

    /** Why the menu ended, as `onLeave` was told; null while it is open. */
    public var leftWith: MenuLeaveReason? = null
        private set

    /** How often a handler asked for a [MenuClick.refresh]. */
    public var refreshes: Int = 0
        private set

    /** The menu a handler opened in place of this one, with its state; null while none was. */
    public var opened: Opened? = null
        private set

    /** Ticks [tick] let pass since the menu opened. */
    public var ticks: Long = 0
        private set

    /** The layout the menu shows now, which follows the state for a menu that declares `layout { }`. */
    public val layout: MenuLayout get() = spec.layoutFor(state)

    // Shared with the menus next() hands over, as the real work and its guard belong to the player.
    private var work = PlayerWork()

    // As the real session counts: the intervals ticked through, the interval the loop keeps, when it fires next,
    // and a generation that changes whenever a draw changes the interval.
    private var ticked = 0L
    private var interval = 0
    private var nextTickAt = 0L
    private var tickGeneration = 0
    private var draws = 0L

    // Navigation a push chain carried here, handed on by next.
    private var history: MenuHistory = MenuHistory.NONE
        set(value) {
            field = value
            redraw()
        }

    private var render: MenuRender<S> = spec.draw(state, player, MenuHistory.NONE)
    private val control = Control()
    private val held = HashMap<Int, ItemStack>()
    private val handedBack = mutableListOf<ItemStack>()

    init {
        scheduleTicks()
    }

    /**
     * Lets [ticks] pass: a menu that ticks runs its `onTick` and draws again with its render's ticks advanced, as on
     * a server, at every interval it crosses, its interval asked from the state after every draw. Throws
     * [IllegalArgumentException] for fewer than one tick.
     */
    public fun tick(ticks: Int = 1) {
        require(ticks >= 1) { "tick at least once, not $ticks" }
        val until = this.ticks + ticks
        while (isOpen && interval > 0 && nextTickAt <= until) {
            this.ticks = nextTickAt
            ticked += interval
            val generation = tickGeneration
            val running = interval
            runTick()
            if (generation == tickGeneration) nextTickAt += running
        }
        this.ticks = until
    }

    private fun runTick() {
        val hook = spec.onTick
        if (hook != null) {
            val before = draws
            MenuTick(player, state, ticked, control).hook()
            if (!isOpen || draws != before) return
        }
        redraw()
    }

    private fun redraw() {
        render = spec.draw(state, player, history, ticked)
        draws++
        scheduleTicks()
    }

    private fun scheduleTicks() {
        val now = spec.intervalFor(state)
        if (now == interval) return
        interval = now
        tickGeneration++
        nextTickAt = ticks + now
    }

    /** What each input slot holds now, by slot. */
    public val inputs: Map<Int, ItemStack> get() = held.toSortedMap().mapValues { it.value.clone() }

    /** What the inputs held when the menu closed, given back to the player, in slot order. */
    public val returned: List<ItemStack> get() = handedBack.map { it.clone() }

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
        require(slot in 0 until layout.size) { "slot $slot is outside $layout" }
        val handler = render.handlers[slot] ?: return false
        MenuClick(player, state, slot, type, control).handler()
        return true
    }

    /**
     * Places [item] into input slot [slot] as the player would from their cursor, a left click putting all it
     * can and a right click one, and returns what is left on the cursor, or null when nothing is. The input's
     * check and cap apply, and its change handler runs when something moved. Throws [IllegalArgumentException]
     * when [slot] is not an input slot and [IllegalStateException] once the menu has closed.
     */
    public fun put(slot: Int, item: ItemStack, type: ClickType = ClickType.LEFT): ItemStack? {
        check(isOpen) { "the menu has closed" }
        require(slot in spec.inputSlots) { "slot $slot is not an input slot" }
        require(type == ClickType.LEFT || type == ClickType.RIGHT) { "put places from the cursor with a left or right click, not $type" }
        val moves = InputMoves(spec.inputSlots, held, NoPlayer, item.clone())
        moves.click(slot, type, -1)
        if (moves.changed.isNotEmpty()) changed(slot, type)
        return moves.cursor
    }

    /** Copies of what [input]'s slots hold, in slot order. */
    public fun items(input: MenuInput): List<ItemStack> = control.items(input)

    private fun changed(slot: Int, type: ClickType) {
        val input = spec.inputSlots[slot] ?: return
        val handler = spec.inputChanges[input] ?: return
        MenuClick(player, state, slot, type, control).handler()
    }

    /** Closes the menu as the player pressing Escape would, running its close and leave handlers. */
    public fun close() {
        leave(MenuLeaveReason.CLOSED)
    }

    /**
     * Ends the menu as [reason] would on a server, the player leaving or the runtime closing, running its close
     * and leave handlers once; nothing happens once it has ended. See [leaveWithoutClose] for the ends `onClose` misses.
     */
    public fun leave(reason: MenuLeaveReason) {
        end(reason, closeHandler = true)
    }

    /**
     * Ends the menu as [leave] does but without its close handler, as a server does for a session that never opened and
     * at a shutdown where the platform refuses the player's thread: what must happen for every session belongs in
     * `onLeave`, and this shows a test that it does.
     */
    public fun leaveWithoutClose(reason: MenuLeaveReason = MenuLeaveReason.SHUT_DOWN) {
        end(reason, closeHandler = false)
    }

    private fun end(reason: MenuLeaveReason, closeHandler: Boolean) {
        if (!isOpen) return
        isOpen = false
        leftWith = reason
        handedBack += held.toSortedMap().values
        held.clear()
        if (reason == MenuLeaveReason.SHUT_DOWN) work.shutDown = true
        try {
            if (closeHandler) spec.onClose?.invoke(state, player)
            spec.onLeave?.invoke(state, player, reason)
        } finally {
            if (reason == MenuLeaveReason.LEFT || reason == MenuLeaveReason.SHUT_DOWN) work.cancel()
        }
    }

    /**
     * The menu a handler opened, which must be [menu], open at the state it was given, to test the next
     * step. Throws [IllegalStateException] when no menu or another one was opened.
     */
    public fun <T : Any> next(menu: MenuSpec<T>): FakeMenu<T> {
        val next = checkNotNull(opened) { "no menu was opened" }
        check(next.spec === menu) { "another menu was opened" }
        // The opened spec is this menu, checked above, so its state has this menu's type.
        @Suppress("UNCHECKED_CAST")
        return FakeMenu(menu, next.state as T, player, scope).also {
            it.work = work
            it.history = next.history
        }
    }

    /**
     * The menu as text, for a golden test: the title, then one line per row with a letter per item,
     * `.` for an empty slot and `_` for an input slot, then what each letter shows and the slots a click
     * acts on, then, for a menu with inputs, what each input slot holds. Equal items share a letter, given
     * in the order they first appear.
     */
    public fun snapshot(): String = buildString {
        val icons = render.icons
        val shown = render.layout
        val letters = LinkedHashMap<ItemSpec, Char>()
        for (slot in 0 until shown.size) {
            icons[slot]?.let { item -> letters.getOrPut(item) { LETTERS[letters.size % LETTERS.length] } }
        }
        append("title: ").append(title)
        if (titleValues.isNotEmpty()) append(' ').append(titleValues)
        append('\n')
        for (row in 0 until shown.size / shown.columns) {
            val line = (0 until shown.columns).map { column ->
                val slot = row * shown.columns + column
                if (slot in spec.inputSlots) '_' else icons[slot]?.let(letters::getValue) ?: '.'
            }
            append(line.joinToString(" ")).append('\n')
        }
        letters.forEach { (item, letter) -> append(letter).append(": ").append(item).append('\n') }
        append("buttons: ").append(buttons.joinToString(", "))
        if (spec.inputSlots.isNotEmpty()) {
            val contents = spec.inputSlots.keys.sorted().joinToString(", ") { slot ->
                held[slot]?.let { "$slot=${it.type} x${it.amount}" } ?: "$slot=empty"
            }
            append("\ninputs: ").append(contents)
        }
    }

    override fun toString(): String = "FakeMenu($layout, $state, open=$isOpen)"

    /** A menu a handler opened, at [state]. */
    @SculkExperimental
    public class Opened internal constructor(
        public val spec: MenuSpec<*>,
        public val state: Any,
        internal val history: MenuHistory = MenuHistory.NONE,
    ) {
        override fun toString(): String = "Opened(${spec.layout}, $state)"
    }

    private inner class Control : MenuControl<S> {
        override fun update(transform: (S) -> S) {
            if (!isOpen) return
            state = transform(state)
            redraw()
        }

        override fun refresh() {
            if (!isOpen) return
            refreshes++
            redraw()
        }

        override fun redraw() {
            if (isOpen) this@FakeMenu.redraw()
        }

        override fun close() {
            leave(MenuLeaveReason.CLOSED)
        }

        override fun <T : Any> show(menu: MenuSpec<T>, state: T) {
            if (!isOpen) return
            leave(MenuLeaveReason.REPLACED)
            opened = Opened(menu, state)
        }

        override fun launch(block: suspend CoroutineScope.() -> Unit): Job = workScope().launch(block = block).also { work.jobs += it }

        override fun launchExclusive(key: Any, block: suspend CoroutineScope.() -> Unit): Job? {
            val scope = workScope()
            return work.exclusive.start(player.uniqueId, key) { start -> scope.launch(start = start, block = block) }?.also {
                work.jobs += it
            }
        }

        private fun workScope(): CoroutineScope {
            check(!work.shutDown) { "the runtime has closed, so nothing launched from a menu runs any more" }
            return scope
                ?: throw UnsupportedOperationException(
                    "FakeMenu runs launched work only on a scope it is given: FakeMenu(..., scope = this)",
                )
        }

        override fun items(input: MenuInput): List<ItemStack> = input.slots.mapNotNull { held[it]?.clone() }

        override fun take(input: MenuInput): List<ItemStack> = input.slots.mapNotNull { held.remove(it) }

        override fun <T : Any> push(menu: MenuSpec<T>, state: T) = go(Visit(menu, state), history.pushed(Visit(spec, this@FakeMenu.state)))

        override fun back(): Boolean {
            val previous = history.back.lastOrNull() ?: return false
            go(previous, history.wentBack(Visit(spec, state)))
            return true
        }

        override fun forward(): Boolean {
            val next = history.forward.lastOrNull() ?: return false
            go(next, history.wentForward(Visit(spec, state)))
            return true
        }

        override val canGoBack: Boolean get() = history.back.isNotEmpty()

        override val canGoForward: Boolean get() = history.forward.isNotEmpty()

        private fun go(to: Visit<*>, carried: MenuHistory) {
            if (!isOpen) return
            leave(MenuLeaveReason.REPLACED)
            to.reopen(
                object : MenuNavigation {
                    override fun <T : Any> openNext(next: MenuSpec<T>, state: T, history: MenuHistory) {
                        opened = Opened(next, state, history)
                    }
                },
                carried,
            )
        }
    }

    /** What the player's handlers launched, across their menus. */
    private class PlayerWork {
        val exclusive = ExclusiveJobs()
        val jobs = mutableListOf<Job>()
        var shutDown = false

        fun cancel() {
            jobs.forEach { it.cancel() }
            jobs.clear()
        }
    }

    // put() moves from a cursor only; nothing reaches the player's inventory.
    private object NoPlayer : PlayerStacks {
        override fun get(index: Int): ItemStack? = null

        override fun set(index: Int, item: ItemStack?): Unit = error("put never reaches the player's inventory")
    }

    private companion object {
        const val LETTERS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    }
}
