package studio.sculk.bench

import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import net.kyori.adventure.key.Key
import org.bukkit.Material
import studio.sculk.item.ItemSpec
import studio.sculk.item.TooltipPart
import studio.sculk.item.item

/**
 * Item specs as a menu render or a reward builds them: [build] a typical shop icon, and [compare]
 * two equal specs, which the menu diff does for every slot it keeps. Turning a spec into an
 * `ItemStack` needs a server; the macro suite measures it.
 */
@State(Scope.Benchmark)
class ItemBenchmark {
    private lateinit var left: ItemSpec
    private lateinit var right: ItemSpec
    private var price = 0

    @Setup
    fun setUp() {
        left = icon(250)
        right = icon(250)
    }

    @Benchmark
    fun build(): ItemSpec = icon(price++ and 1023)

    @Benchmark
    fun compare(): Boolean = left == right

    private fun icon(price: Int): ItemSpec = item(Material.DIAMOND_SWORD) {
        name = "<primary>Sculk Blade"
        lore("<muted>Hums when the Warden is near.", "<muted>Costs <value>$price</value> coins")
        enchant(SHARPNESS, 5)
        hide(TooltipPart.ENCHANTMENTS)
        unbreakable = true
    }

    private companion object {
        val SHARPNESS: Key = Key.key("minecraft:sharpness")
    }
}
