package studio.sculk.itemsadder

import dev.lone.itemsadder.api.CustomBlock
import dev.lone.itemsadder.api.CustomFurniture
import dev.lone.itemsadder.api.CustomStack
import dev.lone.itemsadder.api.Events.ItemsAdderLoadDataEvent
import net.kyori.adventure.key.Key
import org.bukkit.Location
import org.bukkit.block.Block
import org.bukkit.entity.Entity
import org.bukkit.inventory.ItemStack
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.event.EventPriority
import studio.sculk.execution.SculkScope
import studio.sculk.item.CustomBlocks
import studio.sculk.item.CustomItemSource
import studio.sculk.item.ItemLoadSignal
import studio.sculk.item.ItemsNotLoaded
import studio.sculk.paper.PaperRuntime
import studio.sculk.item.CustomFurniture as SculkFurniture

/** The [CustomItemSource] over ItemsAdder's API; loaded by name only once ItemsAdder's classes are present. */
internal class ItemsAdderAdapter(runtime: PaperRuntime) : CustomItemSource {
    private val signal = ItemLoadSignal()

    override val plugin: String = "ItemsAdder"
    override val namespace: String = ItemsAdderIds.NAMESPACE
    override val ownNamespaces: Boolean = true
    override val isLoaded: Boolean get() = signal.isLoaded

    init {
        runtime.events.listen(ItemsAdderLoadDataEvent::class, EventPriority.MONITOR) { signal.loaded() }
        // ItemsAdder may have loaded before this plugin asked; its registered ids stand in for its deprecated flag.
        if (CustomStack.getNamespacedIdsInRegistry().isNotEmpty()) signal.loaded()
    }

    override fun ids(): Set<Key> = if (isLoaded) keys(CustomStack.getNamespacedIdsInRegistry()) else emptySet()

    override fun onLoad(scope: SculkScope, action: () -> Unit): SculkHandle = signal.onLoad(scope, action)

    override fun create(id: Key, amount: Int): ItemStack? {
        if (!isLoaded) return null
        val name = ItemsAdderIds.id(id) ?: return null
        // ItemsAdder may hand out its template stack; never let a caller change it.
        return CustomStack.getInstance(name)?.itemStack?.clone()?.apply { this.amount = amount }
    }

    override fun identify(stack: ItemStack): Key? = CustomStack.byItemStack(stack)?.namespacedID?.let(ItemsAdderIds::key)

    override val blocks: CustomBlocks = object : CustomBlocks {
        override fun ids(): Set<Key> = if (isLoaded) keys(CustomBlock.getNamespacedIdsInRegistry()) else emptySet()

        override fun identify(block: Block): Key? = CustomBlock.byAlreadyPlaced(block)?.namespacedID?.let(ItemsAdderIds::key)

        override fun place(id: Key, location: Location): SculkResult<Unit> {
            if (!isLoaded) return ItemsNotLoaded(plugin)
            val name = ItemsAdderIds.id(id)?.takeIf(CustomBlock::isInRegistry) ?: return unknown("ItemsAdder block", id)
            CustomBlock.place(name, location) ?: return unknown("ItemsAdder block", id)
            return SculkResult.success(Unit)
        }

        override fun remove(block: Block): Boolean = CustomBlock.byAlreadyPlaced(block) != null && CustomBlock.remove(block.location)
    }

    override val furniture: SculkFurniture = object : SculkFurniture {
        override fun ids(): Set<Key> = if (isLoaded) keys(CustomFurniture.getNamespacedIdsInRegistry()) else emptySet()

        override fun identify(entity: Entity): Key? = CustomFurniture.byAlreadySpawned(entity)?.namespacedID?.let(ItemsAdderIds::key)

        override fun place(id: Key, location: Location): SculkResult<Entity> {
            if (!isLoaded) return ItemsNotLoaded(plugin)
            val name = ItemsAdderIds.id(id)?.takeIf { it in CustomFurniture.getNamespacedIdsInRegistry() }
                ?: return unknown("ItemsAdder furniture", id)
            val placed = CustomFurniture.spawn(name, location.block)?.entity
                ?: return SculkFailure.InvalidInput("ItemsAdder furniture ${id.asString()}", "a free spot", location.toString())
            return SculkResult.success(placed)
        }

        override fun remove(entity: Entity): Boolean {
            if (CustomFurniture.byAlreadySpawned(entity) == null) return false
            CustomFurniture.remove(entity, false)
            return true
        }
    }

    private fun keys(ids: Collection<String>): Set<Key> = ids.mapNotNullTo(LinkedHashSet(), ItemsAdderIds::key)

    private fun unknown(what: String, id: Key) = SculkFailure.InvalidInput(what, "an id $plugin defines", id.asString())
}
