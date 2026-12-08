@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.ItemStack
import studio.sculk.annotation.SculkExperimental

/**
 * Slots of a menu the player may put items into, such as a deposit box, a sell grid or a recipe editor's
 * inputs, declared with [MenuBuilder.input]. What the slots hold belongs to the player until a handler
 * [takes][MenuClick.take] it: whatever is left when the menu closes, the player leaves or the plugin
 * disables goes back to the player's inventory, and what does not fit is dropped at their feet.
 *
 * Every move in or out of an input slot is made by Sculk, never by the client's click: a left or right
 * click, shift-click from either side, a number key, the offhand key and a drag across input slots are
 * each checked against [accepts][MenuBuilder.input] and [max], and the item counts on both sides always
 * add up to what they were. Double-click collect, drops from an input slot and middle clicks are refused.
 * Equal by identity; use the value [MenuBuilder.input] returned.
 */
@SculkExperimental
public class MenuInput internal constructor(
    /** The menu slots this input owns, in the order a shift-click fills them. */
    public val slots: List<Int>,
    /** The most items one of these slots holds; an item's own maximum stack size lowers it. */
    public val max: Int,
    internal val accepts: (ItemStack) -> Boolean,
) {
    override fun toString(): String = "MenuInput($slots, max $max)"
}

/** A player's own inventory as Sculk moves items in it, by `PlayerInventory` index. */
internal interface PlayerStacks {
    operator fun get(index: Int): ItemStack?

    operator fun set(index: Int, item: ItemStack?)
}

/**
 * The item moves of input slots, made by Sculk with the click cancelled. Each move takes exactly what it
 * puts, so the items on the cursor, in the player's inventory and in the input slots always total what
 * they did: the conservation the fuzz test checks over random click sequences. Runs on the player's thread.
 */
internal class InputMoves(
    private val inputs: Map<Int, MenuInput>,
    /** What each input slot holds; the session's own copy, which the inventory only displays. */
    private val held: MutableMap<Int, ItemStack>,
    private val player: PlayerStacks,
    cursor: ItemStack?,
    /** Whether [input] takes [item]; an author's predicate that throws refuses. */
    private val accepts: (MenuInput, ItemStack) -> Boolean = { input, item -> input.accepts(item) },
) {
    var cursor: ItemStack? = cursor.orNull()
        private set

    /** Input slots whose contents changed, for the session to display and report. */
    val changed = linkedSetOf<Int>()

    /** Player inventory indexes whose contents changed, for the session to write back. */
    val touched = linkedSetOf<Int>()

    private val order: List<Int> = inputs.values.distinct().flatMap { it.slots }

    /** A click of [type] on input slot [slot]; [hotbar] is the number key pressed, for [ClickType.NUMBER_KEY]. */
    fun click(slot: Int, type: ClickType, hotbar: Int) {
        val input = inputs[slot] ?: return
        when (type) {
            ClickType.LEFT -> left(slot, input)
            ClickType.RIGHT -> right(slot, input)
            ClickType.SHIFT_LEFT, ClickType.SHIFT_RIGHT -> toPlayer(slot)
            ClickType.NUMBER_KEY -> if (hotbar in 0..8) swap(slot, input, hotbar)
            ClickType.SWAP_OFFHAND -> swap(slot, input, OFFHAND)
            else -> Unit
        }
    }

    /** A shift-click on the player's inventory index [index]: as much of it as the inputs take moves in. */
    fun fromPlayer(index: Int) {
        val stack = player[index].orNull() ?: return
        var left = stack.amount
        // Topping up stacks already there first, then empty slots, as vanilla does.
        for (pass in 0..1) {
            for (slot in order) {
                if (left == 0) break
                val input = inputs.getValue(slot)
                val here = held[slot]
                if (pass == 0 && (here == null || !here.isSimilar(stack))) continue
                if (pass == 1 && here != null) continue
                if (!takes(input, stack)) continue
                val room = cap(input, stack) - (here?.amount ?: 0)
                val moved = minOf(room, left)
                if (moved <= 0) continue
                held[slot] = stack.copy((here?.amount ?: 0) + moved)
                left -= moved
                changed += slot
            }
        }
        if (left == stack.amount) return
        player[index] = if (left == 0) null else stack.copy(left)
        touched += index
    }

    private fun left(slot: Int, input: MenuInput) {
        val hand = cursor
        val here = held[slot]
        when {
            hand == null && here == null -> Unit

            hand == null -> {
                cursor = here
                held.remove(slot)
                changed += slot
            }

            !takes(input, hand) -> Unit

            here == null || here.isSimilar(hand) -> place(slot, input, hand, hand.amount)

            // Unlike stacks swap, but only whole: the cursor's stack must fit the slot.
            hand.amount <= cap(input, hand) -> {
                held[slot] = hand
                cursor = here
                changed += slot
            }
        }
    }

    private fun right(slot: Int, input: MenuInput) {
        val hand = cursor
        val here = held[slot]
        when {
            hand == null && here == null -> Unit

            hand == null && here != null -> {
                val half = (here.amount + 1) / 2
                cursor = here.copy(half)
                if (here.amount - half == 0) held.remove(slot) else held[slot] = here.copy(here.amount - half)
                changed += slot
            }

            hand == null || !takes(input, hand) -> Unit

            here == null || here.isSimilar(hand) -> place(slot, input, hand, 1)

            hand.amount <= cap(input, hand) -> {
                held[slot] = hand
                cursor = here
                changed += slot
            }
        }
    }

    // Moves up to [count] of the cursor's [hand] into [slot], within its cap.
    private fun place(slot: Int, input: MenuInput, hand: ItemStack, count: Int) {
        val here = held[slot]
        val moved = minOf(count, cap(input, hand) - (here?.amount ?: 0))
        if (moved <= 0) return
        held[slot] = hand.copy((here?.amount ?: 0) + moved)
        cursor = if (hand.amount == moved) null else hand.copy(hand.amount - moved)
        changed += slot
    }

    private fun swap(slot: Int, input: MenuInput, index: Int) {
        val theirs = player[index].orNull()
        val here = held[slot]
        if (theirs == null && here == null) return
        if (theirs != null && (!takes(input, theirs) || theirs.amount > cap(input, theirs))) return
        if (theirs == null) held.remove(slot) else held[slot] = theirs
        player[index] = here
        changed += slot
        touched += index
    }

    private fun toPlayer(slot: Int) {
        val here = held[slot] ?: return
        val left = give(here)
        if (left == here.amount) return
        if (left == 0) held.remove(slot) else held[slot] = here.copy(left)
        changed += slot
    }

    /** Puts [stack] into the player's inventory as a shift-click would and returns how many did not fit. */
    fun give(stack: ItemStack): Int {
        var left = stack.amount
        val limit = stack.maxStackSize.coerceAtLeast(1)
        for (pass in 0..1) {
            for (index in PLAYER_ORDER) {
                if (left == 0) return 0
                val there = player[index].orNull()
                if (pass == 0 && (there == null || !there.isSimilar(stack))) continue
                if (pass == 1 && there != null) continue
                val moved = minOf(limit - (there?.amount ?: 0), left)
                if (moved <= 0) continue
                player[index] = stack.copy((there?.amount ?: 0) + moved)
                touched += index
                left -= moved
            }
        }
        return left
    }

    /**
     * Whether a drag that leaves [after] in the menu's slots may go ahead: every slot it reaches is an input
     * slot that takes the item, within the cap, and holds nothing or the same item now.
     */
    fun allows(after: Map<Int, ItemStack>): Boolean = after.all { (slot, item) ->
        val input = inputs[slot] ?: return@all false
        val here = held[slot]
        takes(input, item) && item.amount <= cap(input, item) && (here == null || here.isSimilar(item))
    }

    private fun takes(input: MenuInput, item: ItemStack): Boolean = accepts(input, item)

    companion object {
        const val OFFHAND = 40

        // A shift-click out of a menu fills the hotbar from its right end, then the storage rows from the bottom up.
        val PLAYER_ORDER: List<Int> = (8 downTo 0) + (35 downTo 9)

        fun cap(input: MenuInput, item: ItemStack): Int = minOf(input.max, item.maxStackSize.coerceAtLeast(1))
    }
}

internal fun ItemStack?.orNull(): ItemStack? = this?.takeUnless { it.isEmpty || it.amount <= 0 }

internal fun ItemStack.copy(amount: Int): ItemStack = clone().also { it.amount = amount }
