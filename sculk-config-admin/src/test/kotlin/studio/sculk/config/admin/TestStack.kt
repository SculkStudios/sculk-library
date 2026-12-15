package studio.sculk.config.admin

import org.bukkit.Material
import org.bukkit.inventory.ItemStack

/** An item stack that needs no server, as Paper's own stacks delegate to the server's item registry. */
internal class TestStack(private val kind: Material, private var count: Int = 1) : ItemStack() {
    override fun getType(): Material = kind

    override fun getAmount(): Int = count

    override fun setAmount(amount: Int) {
        count = amount
    }

    override fun isEmpty(): Boolean = count <= 0 || kind == Material.AIR

    override fun clone(): ItemStack = TestStack(kind, count)

    override fun toString(): String = "$kind x$count"
}
