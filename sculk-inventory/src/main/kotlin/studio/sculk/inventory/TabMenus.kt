@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec
import studio.sculk.text.Text

/**
 * The state of a [TabMenu]: which tab is selected and each tab's own state, kept while another tab shows.
 * Equal when both are, so a menu redraws only for a real change.
 */
@SculkExperimental
public class TabState<S : Any> internal constructor(
    /** The id of the selected tab. A tab the player may not use is never shown; the first one they may use is instead. */
    public val selected: String,
    private val states: Map<String, S>,
) {
    /** Every tab's id, in the order the tabs were declared. */
    public val tabs: Set<String> get() = states.keys

    /** The state of [tab]. */
    public fun state(tab: String): S = requireNotNull(states[tab]) { "this menu has no tab '$tab'" }

    /** This state with [tab] selected; selecting it this way runs no tab change hook. */
    public fun select(tab: String): TabState<S> {
        require(tab in states) { "this menu has no tab '$tab'" }
        return TabState(tab, states)
    }

    /** This state with [tab]'s state replaced by [transform] of it. */
    public fun update(tab: String, transform: (S) -> S): TabState<S> = TabState(selected, states + (tab to transform(state(tab))))

    override fun equals(other: Any?): Boolean = other is TabState<*> && other.selected == selected && other.states == states

    override fun hashCode(): Int = 31 * selected.hashCode() + states.hashCode()

    override fun toString(): String = "TabState($selected, $states)"
}

/**
 * A menu of tabs: a row of tab buttons, and under them the selected tab's own render drawn from that tab's
 * own state. Switching tabs is a state change, so the view stays open and only the slots that differ are
 * written, unless the title changes with the tab. Tabs a player may not see take no button; tabs they may
 * not use show a disabled button. Both are checked again at every click, so a permission taken away while
 * the menu is open takes effect on the next click.
 *
 * ```kotlin
 * data class Browse(val offset: Int = 0)
 *
 * val shop = tabMenu<Browse>(MenuLayout.chest(6)) {
 *     title("<primary>Shop")
 *     buttons(listOf(0, 1, 2))
 *     tab("tools", Browse()) {
 *         icon = item(Material.IRON_PICKAXE) { name = "Tools" }
 *         render { state -> scroll(1..5, 0..8, { tools }, state.offset, { it.icon }) { tool -> buy(player, tool) } }
 *     }
 *     tab("staff", Browse()) {
 *         icon = item(Material.COMMAND_BLOCK) { name = "Staff" }
 *         permission("shop.staff")
 *         render { ... }
 *     }
 *     onTabChange { player, _, _ -> player.playSound(click) }
 * }
 * menus.show(player, shop.menu, shop.start())
 * ```
 */
@SculkExperimental
public class TabMenu<S : Any> internal constructor(
    /** The menu to open, at a state from [start]. */
    public val menu: MenuSpec<TabState<S>>,
    private val tabs: List<TabSpec<S>>,
) {
    /** The tabs' ids, in order. */
    public val ids: List<String> get() = tabs.map { it.id }

    /** A first state with [selected] selected and every tab at its initial state. */
    public fun start(selected: String = tabs.first().id): TabState<S> =
        TabState(tabs.first().id, tabs.associate { it.id to it.initial }).select(selected)
}

internal class TabSpec<S : Any>(
    val id: String,
    val initial: S,
    val icon: ItemSpec,
    val selectedIcon: ItemSpec,
    val disabledIcon: ItemSpec,
    val visible: (Player) -> Boolean,
    val enabled: (Player) -> Boolean,
    val render: MenuRender<S>.(S) -> Unit,
)

/** Builds one tab of a [TabMenu]; see [TabMenuBuilder.tab]. */
@SculkExperimental
@MenuDsl
public class TabBuilder<S : Any> internal constructor(private val id: String, private val initial: S) {
    private var visible: (Player) -> Boolean = { true }
    private var enabled: (Player) -> Boolean = { true }
    private var render: MenuRender<S>.(S) -> Unit = {}

    /** The tab's button. Required. */
    public var icon: ItemSpec? = null

    /** The button while this tab is selected; [icon] when unset. */
    public var selectedIcon: ItemSpec? = null

    /** The button while the player may see but not use this tab; [icon] when unset. */
    public var disabledIcon: ItemSpec? = null

    /** Shows this tab only to players who have [node]. */
    public fun permission(node: String) {
        visibleTo { it.hasPermission(node) }
    }

    /** Shows this tab only to players [predicate] accepts, asked on the player's thread at every draw and click. */
    public fun visibleTo(predicate: (Player) -> Boolean) {
        visible = predicate
    }

    /** Lets only players [predicate] accepts open this tab; others see [disabledIcon]. Asked at every draw and click. */
    public fun enabledFor(predicate: (Player) -> Boolean) {
        enabled = predicate
    }

    /** Draws the tab's slots from its own state; the tab buttons' slots are not this render's to fill. */
    public fun render(draw: MenuRender<S>.(S) -> Unit) {
        render = draw
    }

    internal fun build(): TabSpec<S> {
        val button = requireNotNull(icon) { "tab '$id' needs an icon" }
        return TabSpec(id, initial, button, selectedIcon ?: button, disabledIcon ?: button, visible, enabled, render)
    }
}

/** Builds a [TabMenu]; see [tabMenu]. */
@SculkExperimental
@MenuDsl
public class TabMenuBuilder<S : Any> internal constructor(private val layout: MenuLayout) {
    private val base = MenuBuilder<TabState<S>>(layout)
    private val tabs = mutableListOf<TabSpec<S>>()
    private var buttons: List<Int> = emptyList()
    private var onTabChange: ((Player, String, String) -> Unit)? = null

    /** Renders titles and item names; set it to use a theme. */
    public var text: Text = Text.DEFAULT

    /** Whether the player may use their own inventory while the menu is open; nothing reaches the menu either way. */
    public var allowPlayerInventory: Boolean = false

    /** Shown in button slots no tab takes, as when a player may not see every tab. */
    public var buttonFill: ItemSpec? = null

    /** A fixed title, a MiniMessage template. */
    public fun title(template: String) {
        base.title(template)
    }

    /**
     * A title whose [template] stays fixed and takes [values] from the state as placeholders, never parsed as
     * markup. A title that changes with the tab reopens the view at each switch, as Paper cannot retitle one.
     */
    public fun title(template: String, values: (TabState<S>) -> Map<String, Any?>) {
        base.title(template, values)
    }

    /** The slots of the tab buttons; the visible tabs take them in order. */
    public fun buttons(slots: List<Int>) {
        slots.forEach { require(it in 0 until layout.size) { "button slot $it is outside $layout" } }
        require(slots.toSet().size == slots.size) { "button slots repeat: $slots" }
        buttons = slots
    }

    /** Adds a tab named [id] whose state starts at [initial]. */
    public fun tab(id: String, initial: S, build: TabBuilder<S>.() -> Unit) {
        require(tabs.none { it.id == id }) { "tab '$id' is declared twice" }
        tabs += TabBuilder(id, initial).apply(build).build()
    }

    /** Runs on the player's thread after the player switched tabs with a button, from the tab shown to the one chosen. */
    public fun onTabChange(action: (player: Player, from: String, to: String) -> Unit) {
        onTabChange = action
    }

    /** Placeholders for this player's titles and items, from `sculk-placeholders` or any resolver. */
    public fun placeholders(resolver: (Player) -> TagResolver) {
        base.placeholders(resolver)
    }

    /** Runs when the player closes the menu or leaves, on the player's thread. */
    public fun onClose(action: (state: TabState<S>, player: Player) -> Unit) {
        base.onClose(action)
    }

    /** Runs exactly once however the menu's session ends; see [MenuBuilder.onLeave]. */
    public fun onLeave(action: (state: TabState<S>, player: Player, reason: MenuLeaveReason) -> Unit) {
        base.onLeave(action)
    }

    internal fun build(): TabMenu<S> {
        require(tabs.isNotEmpty()) { "a tab menu needs at least one tab" }
        require(buttons.size >= tabs.size) { "${tabs.size} tabs need as many button slots, not ${buttons.size}" }
        val tabs = tabs.toList()
        val buttons = buttons
        val fill = buttonFill
        val changed = onTabChange
        base.text = text
        base.allowPlayerInventory = allowPlayerInventory
        base.render { state -> drawTabs(state, tabs, buttons, fill, changed) }
        return TabMenu(base.build(), tabs)
    }
}

/** Declares a menu of tabs; see [TabMenu]. */
@SculkExperimental
public fun <S : Any> tabMenu(layout: MenuLayout, build: TabMenuBuilder<S>.() -> Unit): TabMenu<S> =
    TabMenuBuilder<S>(layout).apply(build).build()

/** A tab content slot's key: switching tabs changes every content slot's key, so a click in that tick runs nothing. */
internal data class TabKey(val tab: String, val key: Any?)

private fun <S : Any> MenuRender<TabState<S>>.drawTabs(
    state: TabState<S>,
    tabs: List<TabSpec<S>>,
    buttons: List<Int>,
    fill: ItemSpec?,
    changed: ((Player, String, String) -> Unit)?,
) {
    val viewer = viewer
    val visible = tabs.filter { viewer == null || it.visible(viewer) }
    val usable = visible.filter { viewer == null || it.enabled(viewer) }
    val shown = usable.firstOrNull { it.id == state.selected } ?: usable.firstOrNull()
    buttons.forEachIndexed { index, slot ->
        val tab = visible.getOrNull(index)
        when {
            tab == null -> fill?.let { slot(slot, it) }

            tab === shown -> slot(slot, tab.selectedIcon)

            tab !in usable || shown == null -> slot(slot, tab.disabledIcon)

            else -> slot(slot, tab.icon) {
                // Asked again: the permission may have gone since the draw.
                if (!tab.allows(player)) {
                    control.redraw()
                } else {
                    update { it.select(tab.id) }
                    changed?.invoke(player, shown.id, tab.id)
                }
            }
        }
    }
    shown ?: return
    val content = MenuRender<S>(layout, viewer).apply {
        reserved = buttons.toSet()
        history = this@drawTabs.history
        ticks = this@drawTabs.ticks
    }
    shown.render(content, state.state(shown.id))
    content.icons.forEach { (slot, item) ->
        val handler = content.handlers[slot]?.let { inner ->
            val click: MenuClick<TabState<S>>.() -> Unit = {
                if (!shown.allows(player)) {
                    control.redraw()
                } else {
                    MenuClick(player, this.state.state(shown.id), this.slot, this.click, TabControl(control, shown.id)).inner()
                }
            }
            click
        }
        keyed(slot, item, TabKey(shown.id, content.keys[slot]), handler)
    }
}

private fun TabSpec<*>.allows(player: Player): Boolean = visible(player) && enabled(player)

/** A tab's handlers change only that tab's state; everything else is the session's. */
private class TabControl<S : Any>(private val outer: MenuControl<TabState<S>>, private val tab: String) : MenuControl<S> {
    override fun update(transform: (S) -> S) = outer.update { it.update(tab, transform) }

    override fun refresh() = outer.refresh()

    override fun redraw() = outer.redraw()

    override fun close() = outer.close()

    override fun <T : Any> show(menu: MenuSpec<T>, state: T) = outer.show(menu, state)

    override fun launch(block: suspend CoroutineScope.() -> Unit): Job = outer.launch(block)

    override fun launchExclusive(key: Any, block: suspend CoroutineScope.() -> Unit): Job? = outer.launchExclusive(key, block)

    override fun items(input: MenuInput): List<ItemStack> = outer.items(input)

    override fun take(input: MenuInput): List<ItemStack> = outer.take(input)

    override fun <T : Any> push(menu: MenuSpec<T>, state: T) = outer.push(menu, state)

    override fun back(): Boolean = outer.back()

    override fun forward(): Boolean = outer.forward()

    override val canGoBack: Boolean get() = outer.canGoBack

    override val canGoForward: Boolean get() = outer.canGoForward
}
