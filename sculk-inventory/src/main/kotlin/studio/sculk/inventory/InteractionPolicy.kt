package studio.sculk.inventory

import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryAction

/** What happens to one click while a menu is open. */
internal enum class Verdict {
    /** Refused; nothing moves and no handler runs. */
    CANCEL,

    /** Refused like [CANCEL], and the clicked menu slot's handler runs. */
    BUTTON,

    /** Allowed: a click in the player's own inventory that cannot reach the menu. */
    ALLOW,

    /** A click refused like [CANCEL] whose move Sculk makes itself, or a drag the session checks, for input slots. */
    INPUT,
}

/**
 * The locked interaction policy: nothing enters or leaves a menu except through its handlers. Every
 * route an item can take into the top inventory is closed, including the ones that start in the
 * player's own inventory (shift-click, double-click collect, number keys and the offhand key, drags
 * spanning both inventories). A menu's [MenuInput] slots are the one lane in, and the client's click
 * never moves an item there either: Sculk makes the move itself.
 */
internal object InteractionPolicy {
    // A second event of a double click; the first already ran the handler.
    private val NO_HANDLER =
        setOf(ClickType.DOUBLE_CLICK, ClickType.CREATIVE, ClickType.WINDOW_BORDER_LEFT, ClickType.WINDOW_BORDER_RIGHT, ClickType.UNKNOWN)

    // From the player's own inventory these reach into the menu.
    private val REACHES_MENU = setOf(
        InventoryAction.MOVE_TO_OTHER_INVENTORY,
        InventoryAction.COLLECT_TO_CURSOR,
        InventoryAction.HOTBAR_SWAP,
        InventoryAction.UNKNOWN,
    )

    // The clicks on an input slot Sculk makes itself; every other click there is refused.
    private val INPUT_CLICKS = setOf(
        ClickType.LEFT,
        ClickType.RIGHT,
        ClickType.SHIFT_LEFT,
        ClickType.SHIFT_RIGHT,
        ClickType.NUMBER_KEY,
        ClickType.SWAP_OFFHAND,
    )

    private val SHIFT = setOf(ClickType.SHIFT_LEFT, ClickType.SHIFT_RIGHT)

    /** A menu with [inputs] lets the player use their own inventory, as they could not fill an input otherwise. */
    fun click(
        rawSlot: Int,
        menuSize: Int,
        action: InventoryAction,
        click: ClickType,
        allowPlayerInventory: Boolean,
        inputs: Set<Int> = emptySet(),
    ): Verdict = when {
        rawSlot in inputs -> if (click in INPUT_CLICKS) Verdict.INPUT else Verdict.CANCEL
        rawSlot in 0 until menuSize -> if (click in NO_HANDLER) Verdict.CANCEL else Verdict.BUTTON
        !allowPlayerInventory && inputs.isEmpty() -> Verdict.CANCEL
        inputs.isNotEmpty() && rawSlot >= menuSize && click in SHIFT -> Verdict.INPUT
        action in REACHES_MENU || action.name == "HOTBAR_MOVE_AND_READD" -> Verdict.CANCEL
        else -> Verdict.ALLOW
    }

    /** A drag that reaches only input slots in the menu is [Verdict.INPUT]: the session checks what it would leave there. */
    fun drag(rawSlots: Set<Int>, menuSize: Int, allowPlayerInventory: Boolean, inputs: Set<Int> = emptySet()): Verdict {
        val inMenu = rawSlots.filter { it < menuSize }
        return when {
            inMenu.isEmpty() -> if (allowPlayerInventory || inputs.isNotEmpty()) Verdict.ALLOW else Verdict.CANCEL
            inMenu.all { it in inputs } -> Verdict.INPUT
            else -> Verdict.CANCEL
        }
    }
}
