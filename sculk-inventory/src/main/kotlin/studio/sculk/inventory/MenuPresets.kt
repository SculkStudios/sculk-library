@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import org.bukkit.Material
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec
import studio.sculk.item.item
import studio.sculk.task.Answer
import studio.sculk.task.AnswerOnce
import studio.sculk.text.Text

/** How a [Menus.confirm] menu looks; every field has a default. */
@SculkExperimental
@MenuDsl
public class ConfirmMenu internal constructor() {
    /** The button that answers true. */
    public var yes: ItemSpec = item(Material.LIME_CONCRETE) { name = "<success>Confirm" }

    /** The button that answers false. */
    public var no: ItemSpec = item(Material.RED_CONCRETE) { name = "<danger>Cancel" }

    /** Shown between the buttons, such as what is about to be deleted; nothing when null. */
    public var info: ItemSpec? = null

    /** Renders the title and item names. */
    public var text: Text = Text.DEFAULT
}

/** How a [Menus.pickOne] menu looks; every field has a default. */
@SculkExperimental
@MenuDsl
public class PickMenu internal constructor() {
    /** Rows of the chest, 2 to 6: all but the last show options, the last the page arrows. */
    public var rows: Int = 6

    /** Shown while an earlier page exists. */
    public var previous: ItemSpec = item(Material.ARROW) { name = "<primary>Previous page" }

    /** Shown while a later page exists. */
    public var next: ItemSpec = item(Material.ARROW) { name = "<primary>Next page" }

    /** Shown in the middle of the last row, such as what the choice is for; nothing when null. */
    @SculkExperimental
    public var info: ItemSpec? = null

    /** Renders the title and item names. */
    public var text: Text = Text.DEFAULT
}

/** How a [Menus.pickAmount] menu looks; every field has a default. */
@SculkExperimental
@MenuDsl
public class AmountMenu internal constructor() {
    /** The steps the minus and plus buttons move by, one to three of them, each at least one. */
    public var steps: List<Int> = listOf(1, 10, 64)

    /** The item showing the chosen amount. */
    public var shown: (Int) -> ItemSpec = { amount -> item(Material.PAPER) { name = "<primary>$amount" } }

    /** A button lowering the amount by its step. */
    public var minus: (Int) -> ItemSpec = { step -> item(Material.RED_STAINED_GLASS_PANE) { name = "<danger>-$step" } }

    /** A button raising the amount by its step. */
    public var plus: (Int) -> ItemSpec = { step -> item(Material.LIME_STAINED_GLASS_PANE) { name = "<success>+$step" } }

    /** The button that answers the amount shown. */
    public var done: ItemSpec = item(Material.LIME_CONCRETE) { name = "<success>Done" }

    /** Renders the title and item names. */
    public var text: Text = Text.DEFAULT
}

/**
 * Asks [player] a yes or no question in a small chest menu titled [title], with [values] as placeholders in the
 * title and item names that are never parsed as markup, from a coroutine on any thread. Returns true for the yes button,
 * false for the no button, and [Answer.Cancelled] when the player closes the menu ([Answer.Reason.CLOSED]),
 * another menu replaces it ([Answer.Reason.REPLACED]), they leave ([Answer.Reason.LEFT]) or the runtime closes
 * ([Answer.Reason.SHUT_DOWN]). Cancelling the caller closes the menu. A button answers once however fast it
 * is clicked.
 *
 * ```kotlin
 * val sure = menus.confirm(player, "<danger>Delete <home>?", mapOf("home" to home.name)) { info = home.icon }
 * if (sure.getOrNull() == true) homes.delete(home)
 * ```
 */
@SculkExperimental
public suspend fun Menus.confirm(
    player: Player,
    title: String,
    values: Map<String, Any?> = emptyMap(),
    build: ConfirmMenu.() -> Unit = {},
): Answer<Boolean> {
    val look = ConfirmMenu().apply(build)
    return ask(player, Unit) { asked ->
        menu(MenuLayout.chest(3)) {
            text = look.text
            title(title) { values }
            itemValues(look.text, values)
            render {
                slot(11, look.yes) { if (asked.answer(true)) close() }
                look.info?.let { slot(13, it) }
                slot(15, look.no) { if (asked.answer(false)) close() }
            }
        }
    }
}

/**
 * Asks [player] to pick one of [options], each shown as [icon] of it, in a chest menu of pages titled [title],
 * from a coroutine on any thread as [confirm] asks, with [values] in the title and item names. Returns the
 * option clicked, or [Answer.Cancelled] for the same reasons. Throws [IllegalArgumentException] for no options
 * or a [PickMenu.rows] outside 2 to 6.
 *
 * ```kotlin
 * val kit = menus.pickOne(player, "<primary>Choose a kit", kits, { it.icon })
 * ```
 */
@SculkExperimental
public suspend fun <T> Menus.pickOne(
    player: Player,
    title: String,
    options: List<T>,
    icon: (T) -> ItemSpec,
    values: Map<String, Any?> = emptyMap(),
    build: PickMenu.() -> Unit = {},
): Answer<T> {
    require(options.isNotEmpty()) { "pickOne needs at least one option" }
    val look = PickMenu().apply(build)
    require(look.rows in 2..6) { "a pick menu has 2 to 6 rows, not ${look.rows}" }
    val shown = options.toList()
    return ask(player, 0) { asked ->
        menu<Int>(MenuLayout.chest(look.rows)) {
            text = look.text
            title(title) { values }
            itemValues(look.text, values)
            render { page ->
                val content = (0 until (look.rows - 1) * 9).toList()
                val current = paginate(content, shown, page, icon) { option -> if (asked.answer(option)) close() }
                val last = (look.rows - 1) * 9
                pager(current, last, last + 8, look.previous, look.next) { number -> update { number } }
                look.info?.let { slot(last + 4, it) }
            }
        }
    }
}

/**
 * Asks [player] for a whole number in [range] with minus and plus buttons, starting at [initial], in a chest
 * menu titled [title], from a coroutine on any thread as [confirm] asks. Returns the amount shown when the done
 * button is clicked, or [Answer.Cancelled] for the same reasons. Throws [IllegalArgumentException] for an empty [range], an
 * [initial] outside it or steps that are not one to three positive numbers.
 *
 * ```kotlin
 * val amount = menus.pickAmount(player, "<primary>How many?", 1..stock, initial = 1).getOrNull() ?: return
 * ```
 */
@SculkExperimental
public suspend fun Menus.pickAmount(
    player: Player,
    title: String,
    range: IntRange,
    initial: Int = range.first,
    values: Map<String, Any?> = emptyMap(),
    build: AmountMenu.() -> Unit = {},
): Answer<Int> {
    require(!range.isEmpty()) { "pickAmount needs a range with at least one number" }
    require(initial in range) { "the initial amount $initial is outside $range" }
    val look = AmountMenu().apply(build)
    require(look.steps.size in 1..3 && look.steps.all { it > 0 }) { "an amount menu has one to three positive steps, not ${look.steps}" }
    return ask(player, initial) { asked ->
        menu<Int>(MenuLayout.chest(3)) {
            text = look.text
            title(title) { values }
            render { amount ->
                look.steps.forEachIndexed { index, step ->
                    if (amount > range.first) slot(11 - index, look.minus(step)) { update { (it - step).coerceAtLeast(range.first) } }
                    if (amount < range.last) slot(15 + index, look.plus(step)) { update { (it + step).coerceAtMost(range.last) } }
                }
                slot(13, look.shown(amount))
                // The state is read at the click: the amount the player was shown.
                slot(22, look.done) { if (asked.answer(state)) close() }
            }
        }
    }
}

// The same values fill item names, so an option's label can be a component placeholder.
private fun MenuBuilder<*>.itemValues(text: Text, values: Map<String, Any?>) {
    if (values.isEmpty()) return
    val resolver = text.placeholders(values)
    placeholders { resolver }
}

/**
 * Opens the menu [build] makes for an ask, at [state], and suspends until one of its handlers answers or the
 * session ends, which cancels the ask with the reason it ended.
 */
private suspend fun <S : Any, T> Menus.ask(player: Player, state: S, build: (AnswerOnce<T>) -> MenuSpec<S>): Answer<T> {
    val asked = AnswerOnce<T>()
    val session = MenuSession(this, player, build(asked), state)
    session.onEnd = { reason -> asked.cancel(reason) }
    // Written and read on the player's thread: settled runs after the work, or instead of it once the player left.
    var opened = false
    tasks.onEntity(
        player,
        delayTicks = if (ClickDispatch.active) 1 else 0,
        refused = { asked.cancel(Answer.Reason.SHUT_DOWN) },
        settled = { if (!opened) asked.cancel(Answer.Reason.LEFT) },
    ) {
        if (shutDown) {
            asked.cancel(Answer.Reason.SHUT_DOWN)
        } else {
            session.show()
            opened = true
        }
    }
    return asked.await { session.close() }
}
