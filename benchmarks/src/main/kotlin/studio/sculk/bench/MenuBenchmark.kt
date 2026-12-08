package studio.sculk.bench

import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.Param
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import org.bukkit.Material
import studio.sculk.inventory.MenuLayout
import studio.sculk.inventory.MenuRender
import studio.sculk.inventory.MenuSpec
import studio.sculk.inventory.diff
import studio.sculk.inventory.menu
import studio.sculk.item.ItemSpec
import studio.sculk.item.item

/**
 * A 54-slot menu redrawn after a state change, as `update` does on the player's thread: the render
 * runs and is compared with what the inventory shows, and only [changes] slots differ. Turning the
 * changed specs into item stacks needs a server and is measured by the macro suite.
 */
@State(Scope.Benchmark)
class MenuBenchmark {
    @Param("1", "9", "54")
    var changes: Int = 9

    private lateinit var spec: MenuSpec<Int>
    private lateinit var shown: MenuRender<Int>
    private var state = 0

    @Setup
    fun setUp() {
        val pane = item(Material.GRAY_STAINED_GLASS_PANE) { name = "<muted>Shop" }
        val frames = List(2) { frame ->
            List(54) { slot ->
                item(if (frame == 0) Material.EMERALD else Material.DIAMOND) {
                    name = "<primary>Offer $slot"
                    lore("<muted>Costs <value>${slot * 10}</value> coins", "<muted>Click to buy")
                }
            }
        }
        val count = changes
        spec = menu(MenuLayout.chest(6)) {
            render { state ->
                val frame = frames[state and 1]
                for (slot in 0 until 54) {
                    val icon: ItemSpec = if (slot < count) frame[slot] else pane
                    slot(slot, icon) {}
                }
            }
        }
        shown = spec.draw(state)
    }

    @Benchmark
    fun redraw(): Map<Int, ItemSpec?> {
        val next = spec.draw(++state)
        val writes = diff(shown.icons, next.icons)
        shown = next
        return writes
    }
}
