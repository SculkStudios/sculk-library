@file:OptIn(SculkExperimental::class)

package studio.sculk.item

import org.bukkit.entity.Player
import org.bukkit.inventory.Inventory
import org.bukkit.inventory.ItemStack
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrNull
import studio.sculk.pdc.read

/** How closely a stack must agree with an [ItemSpec] to count as that item; see [ItemSpec.matches]. */
@SculkExperimental
public enum class ItemMatch {
    /** The same material, whatever its name, enchantments or data. */
    TYPE,

    /**
     * The same custom item: for a spec with an [ItemSpec.id], a stack carrying that id, however its
     * name or damage has changed since; for a spec without one, as [EXACT].
     */
    ID,

    /** A stack this spec would create, ignoring only the amount, as `ItemStack.isSimilar` compares. */
    EXACT,
}

/**
 * Whether [stack] is this item under [match]. Null and empty stacks never match. [ItemMatch.EXACT]
 * creates a stack of this spec to compare, so it is the slowest; any thread.
 */
@SculkExperimental
public fun ItemSpec.matches(stack: ItemStack?, match: ItemMatch = ItemMatch.ID): Boolean {
    if (stack == null || stack.isEmpty || stack.type != type) return false
    val id = id
    return when {
        match == ItemMatch.TYPE -> true
        match == ItemMatch.ID && id != null -> stack.read(ItemCompiler.ID).getOrNull() == id
        else -> stack.isSimilar(create())
    }
}

/**
 * Giving, counting and taking items in an inventory. Each call reads or changes a live inventory, so
 * call it on the thread that owns it: the player's region thread on Folia for a player's inventory,
 * the block's region thread for a container, the main thread on Paper.
 */
@SculkExperimental
public object Inventories {
    /**
     * Gives [stack] to [player], dropping at their feet what does not fit, as `/give` does. Returns the
     * number of items dropped; zero when everything fit. [stack] itself is not changed.
     */
    public fun give(player: Player, stack: ItemStack): Int {
        if (stack.isEmpty) return 0
        val leftover = player.inventory.addItem(stack.clone()).values
        leftover.forEach { player.world.dropItemNaturally(player.location, it) }
        return leftover.sumOf { it.amount }
    }

    /** Gives [amount] of [spec] to [player], in as many stacks as it takes; see [give]. */
    public fun give(player: Player, spec: ItemSpec, amount: Int = spec.amount): Int {
        require(amount >= 0) { "an amount is zero or more, not $amount" }
        val one = spec.create()
        val most = one.maxStackSize
        var dropped = 0
        var left = amount
        while (left > 0) {
            val stack = one.clone().apply { this.amount = minOf(left, most) }
            dropped += give(player, stack)
            left -= stack.amount
        }
        return dropped
    }

    /**
     * Puts [stack] into [inventory] as far as it fits and never drops anything: what does not fit stays
     * with the caller, for a reward that waits until there is room. Returns the number of items put in;
     * [stack] itself is not changed.
     */
    public fun tryGive(inventory: Inventory, stack: ItemStack): Int {
        if (stack.isEmpty) return 0
        val leftover = inventory.addItem(stack.clone()).values
        return stack.amount - leftover.sumOf { it.amount }
    }

    /**
     * Puts up to [amount] of [spec] into [inventory], in as many stacks as it takes, and never drops
     * anything. Returns the number of items put in, from zero when it is full to [amount].
     */
    public fun tryGive(inventory: Inventory, spec: ItemSpec, amount: Int = spec.amount): Int {
        require(amount >= 0) { "an amount is zero or more, not $amount" }
        if (amount == 0) return 0
        val one = spec.create()
        val most = one.maxStackSize
        var given = 0
        while (given < amount) {
            val stack = one.clone().apply { this.amount = minOf(amount - given, most) }
            val added = tryGive(inventory, stack)
            given += added
            if (added < stack.amount) break
        }
        return given
    }

    /**
     * Gives up to [amount] of [spec] to [player] without dropping anything, unlike [give]: what does not
     * fit stays with the caller. Returns the number of items given.
     */
    public fun tryGive(player: Player, spec: ItemSpec, amount: Int = spec.amount): Int = tryGive(player.inventory, spec, amount)

    /** How many items in [inventory] are [spec] under [match]. */
    public fun count(inventory: Inventory, spec: ItemSpec, match: ItemMatch = ItemMatch.ID): Int =
        inventory.contents.sumOf { stack -> if (spec.matches(stack, match)) stack?.amount ?: 0 else 0 }

    /**
     * Takes [amount] items that are [spec] under [match] from [inventory], all or nothing: when it
     * holds fewer, nothing is taken and the result is false.
     */
    public fun take(inventory: Inventory, spec: ItemSpec, amount: Int, match: ItemMatch = ItemMatch.ID): Boolean {
        require(amount >= 0) { "an amount is zero or more, not $amount" }
        if (count(inventory, spec, match) < amount) return false
        var left = amount
        val contents = inventory.contents
        for (slot in contents.indices) {
            if (left == 0) break
            val stack = contents[slot]
            if (!spec.matches(stack, match) || stack == null) continue
            val taken = minOf(left, stack.amount)
            left -= taken
            inventory.setItem(slot, if (taken == stack.amount) null else stack.clone().apply { this.amount -= taken })
        }
        return true
    }
}
