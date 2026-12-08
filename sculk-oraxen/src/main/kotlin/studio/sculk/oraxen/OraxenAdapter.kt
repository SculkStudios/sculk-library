package studio.sculk.oraxen

import io.th0rgal.oraxen.api.OraxenBlocks
import io.th0rgal.oraxen.api.OraxenFurniture
import io.th0rgal.oraxen.api.OraxenItems
import io.th0rgal.oraxen.api.events.OraxenItemsLoadedEvent
import net.kyori.adventure.key.Key
import org.bukkit.Location
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.event.EventPriority
import studio.sculk.execution.SculkScope
import studio.sculk.item.CustomBlocks
import studio.sculk.item.CustomFurniture
import studio.sculk.item.CustomItemSource
import studio.sculk.item.ItemLoadSignal
import studio.sculk.item.ItemsNotLoaded
import studio.sculk.paper.PaperRuntime

/** The [CustomItemSource] over Oraxen's API; loaded by name only once Oraxen's classes are present. */
internal class OraxenAdapter(runtime: PaperRuntime) : CustomItemSource {
    private val signal = ItemLoadSignal()

    override val plugin: String = "Oraxen"
    override val namespace: String = OraxenIds.NAMESPACE
    override val ownNamespaces: Boolean = false
    override val isLoaded: Boolean get() = signal.isLoaded

    init {
        runtime.events.listen(OraxenItemsLoadedEvent::class, EventPriority.MONITOR) { signal.loaded() }
        // Oraxen may have loaded before this plugin asked; it keeps no flag, so its item names stand in.
        if (names().isNotEmpty()) signal.loaded()
    }

    // Oraxen's item map is null until its first load.
    private fun names(): Set<String> = OraxenItems.getNames() ?: emptySet()

    override fun ids(): Set<Key> = if (isLoaded) names().mapNotNullTo(LinkedHashSet(), OraxenIds::key) else emptySet()

    override fun onLoad(scope: SculkScope, action: () -> Unit): SculkHandle = signal.onLoad(scope, action)

    override fun create(id: Key, amount: Int): ItemStack? {
        if (!isLoaded) return null
        val name = OraxenIds.id(id)?.takeIf(OraxenItems::exists) ?: return null
        return OraxenItems.getItemById(name)?.build()?.apply { this.amount = amount }
    }

    override fun identify(stack: ItemStack): Key? = OraxenItems.getIdByItem(stack)?.let(OraxenIds::key)

    override val blocks: CustomBlocks = object : CustomBlocks {
        override fun ids(): Set<Key> =
            if (isLoaded) OraxenBlocks.getBlockIDs().mapNotNullTo(LinkedHashSet(), OraxenIds::key) else emptySet()

        override fun identify(block: Block): Key? = OraxenBlocks.getOraxenBlock(block.location)?.itemID?.let(OraxenIds::key)

        override fun place(id: Key, location: Location): SculkResult<Unit> {
            if (!isLoaded) return ItemsNotLoaded(plugin)
            val name = OraxenIds.id(id)?.takeIf { it in OraxenBlocks.getBlockIDs() } ?: return unknown("Oraxen block", id)
            OraxenBlocks.place(name, location)
            return SculkResult.success(Unit)
        }

        override fun remove(block: Block): Boolean =
            OraxenBlocks.getOraxenBlock(block.location) != null && OraxenBlocks.remove(block.location, null as Player?)
    }

    override val furniture: CustomFurniture = object : CustomFurniture {
        override fun ids(): Set<Key> =
            if (isLoaded) OraxenFurniture.getFurnitureIDs().mapNotNullTo(LinkedHashSet(), OraxenIds::key) else emptySet()

        override fun identify(entity: Entity): Key? = OraxenFurniture.getFurnitureMechanic(entity)?.itemID?.let(OraxenIds::key)

        override fun place(id: Key, location: Location): SculkResult<Entity> {
            if (!isLoaded) return ItemsNotLoaded(plugin)
            val name = OraxenIds.id(id)?.takeIf { OraxenFurniture.isFurniture(it) } ?: return unknown("Oraxen furniture", id)
            val placed = OraxenFurniture.place(name, location, location.yaw, BlockFace.UP)
                ?: return SculkFailure.InvalidInput("Oraxen furniture ${id.asString()}", "a free spot", location.toString())
            return SculkResult.success(placed)
        }

        override fun remove(entity: Entity): Boolean =
            OraxenFurniture.isFurniture(entity) && OraxenFurniture.remove(entity, null as Player?)
    }

    private fun unknown(what: String, id: Key) = SculkFailure.InvalidInput(what, "an id $plugin defines", id.asString())
}
