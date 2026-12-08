package studio.sculk.inventory

import org.bukkit.Material
import org.bukkit.inventory.ItemStack

/**
 * An item stack that needs no server: Paper's own stacks delegate to the server's item registry. Stacks of
 * one [type] and [tag] are similar; [max] is the stack size.
 */
internal class TestStack(private val kind: Material, private var count: Int = 1, private val max: Int = 64, val tag: String = "") :
    ItemStack() {
    override fun getType(): Material = kind

    override fun getAmount(): Int = count

    override fun setAmount(amount: Int) {
        count = amount
    }

    override fun getMaxStackSize(): Int = max

    override fun isEmpty(): Boolean = count <= 0 || kind == Material.AIR

    override fun isSimilar(stack: ItemStack?): Boolean = stack is TestStack && stack.kind == kind && stack.tag == tag

    override fun clone(): ItemStack = TestStack(kind, count, max, tag)

    override fun equals(other: Any?): Boolean = other is TestStack && isSimilar(other) && other.count == count

    override fun hashCode(): Int = 31 * (31 * kind.hashCode() + tag.hashCode()) + count

    override fun toString(): String = "$kind${if (tag.isEmpty()) "" else "[$tag]"} x$count"
}

internal fun stack(kind: Material, count: Int = 1, max: Int = 64, tag: String = ""): ItemStack = TestStack(kind, count, max, tag)

/** A player's inventory of 41 slots, as a PlayerInventory indexes them. */
internal class TestPlayerStacks : PlayerStacks {
    val slots = HashMap<Int, ItemStack>()

    override fun get(index: Int): ItemStack? = slots[index]

    override fun set(index: Int, item: ItemStack?) {
        if (item == null) slots.remove(index) else slots[index] = item
    }
}
