package studio.sculk.bench

import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.Blackhole
import kotlinx.benchmark.Param
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.Material
import studio.sculk.inventory.IconCache
import studio.sculk.inventory.MenuLayout
import studio.sculk.inventory.MenuRender
import studio.sculk.inventory.MenuSpec
import studio.sculk.inventory.diff
import studio.sculk.inventory.menu
import studio.sculk.item.ItemSpec
import studio.sculk.item.item
import studio.sculk.text.Text

/**
 * A 54-slot menu redrawn after a state change, as `update` does on the player's thread: the render
 * runs and is compared with what the inventory shows, and only [changes] slots differ. An item stack
 * needs a server, so the `AndRender` variants stand in for building one with what costs most in it:
 * rendering the icon's name and lore through MiniMessage, every time or through the menus' icon cache.
 */
@State(Scope.Benchmark)
class MenuBenchmark {
    @Param("1", "9", "54")
    var changes: Int = 9

    private lateinit var spec: MenuSpec<Int>
    private lateinit var shown: MenuRender<Int>
    private var state = 0

    private val render = { item: ItemSpec, text: Text, resolver: TagResolver ->
        listOfNotNull(item.name).plus(item.lore).map { text.render(it, resolver) }
    }
    private val icons = IconCache(512, render)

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
        spec = menu<Int>(MenuLayout.chest(6)) {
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

    @Benchmark
    fun redrawAndRender(blackhole: Blackhole) {
        redraw().values.forEach { item -> item?.let { blackhole.consume(render(it, Text.DEFAULT, TagResolver.empty())) } }
    }

    @Benchmark
    fun redrawAndRenderCached(blackhole: Blackhole) {
        redraw().values.forEach { item -> item?.let { blackhole.consume(icons.icon(it, Text.DEFAULT, TagResolver.empty())) } }
    }
}
