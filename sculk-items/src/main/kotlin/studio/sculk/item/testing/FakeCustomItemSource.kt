package studio.sculk.item.testing

import net.kyori.adventure.key.Key
import org.bukkit.inventory.ItemStack
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.item.CustomBlocks
import studio.sculk.item.CustomFurniture
import studio.sculk.item.CustomItemSource
import studio.sculk.item.ItemLoadSignal
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A [CustomItemSource] for tests, standing in for Nexo, Oraxen, ItemsAdder or CraftEngine. Items are
 * the ids passed to [define]; nothing is loaded until the test calls [load], which runs the
 * [onLoad] listeners as the plugin's load event would.
 *
 * Item stacks need a server, so [create] builds them with [stacks], which a test on a real server
 * supplies and which otherwise refuses. [identify] knows only stacks this fake created. Blocks and
 * furniture need a world and are not modelled: [blocks] and [furniture] are null. Thread-safe.
 */
@SculkExperimental
public class FakeCustomItemSource(
    override val plugin: String = "FakeItems",
    override val namespace: String = plugin.lowercase(),
    override val ownNamespaces: Boolean = false,
    private val stacks: (Key, Int) -> ItemStack = { _, _ ->
        throw UnsupportedOperationException("An item stack needs a server; give FakeCustomItemSource a stack factory on one.")
    },
) : CustomItemSource {
    private val signal = ItemLoadSignal()
    private val defined = ConcurrentHashMap.newKeySet<Key>()
    private val made = Collections.synchronizedMap(IdentityHashMap<ItemStack, Key>())
    private val asked = CopyOnWriteArrayList<Key>()

    /** Every id [create] was asked for, in order, loaded or not. */
    public val requested: List<Key> get() = asked.toList()

    override val isLoaded: Boolean get() = signal.isLoaded

    override val blocks: CustomBlocks? get() = null

    override val furniture: CustomFurniture? get() = null

    /** Adds items; they become visible once [load] runs, as the plugin's would. */
    public fun define(vararg ids: Key) {
        defined += ids
    }

    /** Finishes a load, or a reload, and runs every [onLoad] listener on the calling thread. */
    public fun load() {
        signal.loaded()
    }

    override fun ids(): Set<Key> = if (isLoaded) defined.toSet() else emptySet()

    override fun onLoad(scope: SculkScope, action: () -> Unit): SculkHandle = signal.onLoad(scope, action)

    override fun create(id: Key, amount: Int): ItemStack? {
        asked += id
        if (!isLoaded || id !in defined) return null
        return stacks(id, amount).also { made[it] = id }
    }

    override fun identify(stack: ItemStack): Key? = made[stack]
}
