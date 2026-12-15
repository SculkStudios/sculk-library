@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.ItemStack
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.item.ItemSpec
import java.util.Locale
import java.util.logging.Level

/**
 * One step of a menu shown as a form, rendered for its player: the [title], the menu's form body when it declares
 * one, and one button per slot a click acts on, in slot order, each labelled with its item's name and first lore
 * line and carrying its [icons] entry.
 */
@SculkInternal
public class MenuForm(
    public val title: Component,
    public val body: Component?,
    public val buttons: List<Component>,
    public val icons: List<ItemSpec>,
)

/**
 * Shows [menu] at [state] to [player] as a sequence of forms, for companion modules such as `sculk-prompts`: each
 * step [ask]s with the menu's buttons and gets the index chosen, or null when the player closed the form, and the
 * choice runs that button's handler exactly as a click on it would. The form then shows the state or menu the click
 * led to, until a handler closes it, the player closes the form, or a step has no buttons. Work a handler launches
 * is waited for before the next step, so the form never shows a state the work is about to change. Runs in the
 * player's coroutine scope of these menus, on their thread; the player leaving or the runtime closing cancels it.
 */
@SculkInternal
public fun <S : Any> Menus.showAsForm(player: Player, menu: MenuSpec<S>, state: S, ask: suspend (MenuForm) -> Int?): Job = launch(player, {
    var next: FormVisit? = FormVisit(Visit(menu, state), MenuHistory.NONE)
    while (next != null) next = next.visit.runAsForm(this@showAsForm, player, next.history, ask)
})

/** The menu a form step moved to, with the navigation it carries. */
internal class FormVisit(val visit: Visit<*>, val history: MenuHistory)

// Steps through one menu until a handler moves to another (returned) or the form ends (null).
private suspend fun <S : Any> Visit<S>.runAsForm(
    menus: Menus,
    player: Player,
    history: MenuHistory,
    ask: suspend (MenuForm) -> Int?,
): FormVisit? {
    var current = state
    while (true) {
        val render = menu.draw(current, player, history)
        val buttons = render.buttons()
        if (buttons.isEmpty()) return null
        val chosen = ask(menu.form(player, current, buttons)) ?: return null
        val button = buttons.getOrNull(chosen) ?: return null
        val handler = render.handlers[button.slot] ?: return null
        val step = FormStep(menus, player, Visit(menu, current), history)
        try {
            MenuClick(player, current, button.slot, ClickType.LEFT, step).handler()
        } catch (failure: Exception) {
            menus.plugin.logger.log(Level.SEVERE, "A menu handler for slot ${button.slot} failed for ${player.name} in a form", failure)
        }
        step.jobs.joinAll()
        if (step.closed) return null
        step.moved?.let { return it }
        current = step.state
    }
}

private fun <S : Any> MenuSpec<S>.form(player: Player, state: S, buttons: List<MenuButton>): MenuForm {
    val resolver = placeholders?.invoke(player) ?: TagResolver.empty()
    val heading = title(state)
    val body = formBody?.invoke(state)?.let { text.render(it.template, TagResolver.resolver(text.placeholders(it.values), resolver)) }
    return MenuForm(
        title = text.render(heading.template, TagResolver.resolver(text.placeholders(heading.values), resolver)),
        body = body,
        buttons = buttons.map { label(it.item, resolver) },
        icons = buttons.map { it.item },
    )
}

// A form button has room for a name and a line under it: the item's name, then its first lore line that says something.
private fun MenuSpec<*>.label(item: ItemSpec, resolver: TagResolver): Component {
    val name = item.name ?: item.type.name.lowercase(Locale.ROOT).replace('_', ' ')
    val first = item.lore.firstOrNull { it.isNotBlank() }
    val template = if (first == null) name else "$name<reset>\n$first"
    return text.render(template, TagResolver.resolver(text.placeholders(item.values), resolver))
}

/** What a handler can ask of a form step: the state it leaves, whether it closed or moved, and the work to wait for. */
private class FormStep<S : Any>(
    private val menus: Menus,
    private val player: Player,
    private val here: Visit<S>,
    private val history: MenuHistory,
) : MenuControl<S> {
    var state: S = here.state
    var closed = false
    var moved: FormVisit? = null
    val jobs = mutableListOf<Job>()

    private val ended: Boolean get() = closed || moved != null

    override fun update(transform: (S) -> S) {
        if (!ended) state = transform(state)
    }

    override fun refresh() {}

    override fun redraw() {}

    override fun close() {
        closed = true
    }

    override fun <T : Any> show(menu: MenuSpec<T>, state: T) {
        if (!ended) moved = FormVisit(Visit(menu, state), MenuHistory.NONE)
    }

    override fun launch(block: suspend CoroutineScope.() -> Unit): Job = menus.launch(player, block).also { jobs += it }

    override fun launchExclusive(key: Any, block: suspend CoroutineScope.() -> Unit): Job? =
        menus.launchExclusive(player, key, block)?.also { jobs += it }

    // A form has no slots to put items in.
    override fun items(input: MenuInput): List<ItemStack> = emptyList()

    override fun take(input: MenuInput): List<ItemStack> = emptyList()

    override fun <T : Any> push(menu: MenuSpec<T>, state: T) {
        if (!ended) moved = FormVisit(Visit(menu, state), history.pushed(Visit(here.menu, this.state)))
    }

    override fun back(): Boolean {
        val previous = history.back.lastOrNull() ?: return false
        if (!ended) moved = FormVisit(previous, history.wentBack(Visit(here.menu, state)))
        return true
    }

    override fun forward(): Boolean {
        val next = history.forward.lastOrNull() ?: return false
        if (!ended) moved = FormVisit(next, history.wentForward(Visit(here.menu, state)))
        return true
    }

    override val canGoBack: Boolean get() = history.back.isNotEmpty()

    override val canGoForward: Boolean get() = history.forward.isNotEmpty()
}
