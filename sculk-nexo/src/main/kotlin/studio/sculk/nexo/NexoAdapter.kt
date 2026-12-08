package studio.sculk.nexo

import com.nexomc.nexo.api.NexoBlocks
import com.nexomc.nexo.api.NexoFurniture
import com.nexomc.nexo.api.NexoItems
import com.nexomc.nexo.api.events.NexoItemsLoadedEvent
import net.kyori.adventure.key.Key
import org.bukkit.Location
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.entity.Entity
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

/** The [CustomItemSource] over Nexo's API; loaded by name only once Nexo's classes are present. */
internal class NexoAdapter(runtime: PaperRuntime) : CustomItemSource {
    private val signal = ItemLoadSignal()

    override val plugin: String = "Nexo"
    override val namespace: String = NexoIds.NAMESPACE
    override val ownNamespaces: Boolean = false
    override val isLoaded: Boolean get() = signal.isLoaded

    init {
        runtime.events.listen(NexoItemsLoadedEvent::class, EventPriority.MONITOR) { signal.loaded() }
        // Nexo may have loaded before this plugin asked; it keeps no flag, so its item names stand in.
        if (NexoItems.itemNames().isNotEmpty()) signal.loaded()
    }

    override fun ids(): Set<Key> = if (isLoaded) NexoItems.itemNames().mapNotNullTo(LinkedHashSet(), NexoIds::key) else emptySet()

    override fun onLoad(scope: SculkScope, action: () -> Unit): SculkHandle = signal.onLoad(scope, action)

    override fun create(id: Key, amount: Int): ItemStack? {
        if (!isLoaded) return null
        val name = NexoIds.id(id) ?: return null
        return NexoItems.itemFromId(name)?.build()?.apply { this.amount = amount }
    }

    override fun identify(stack: ItemStack): Key? = NexoItems.idFromItem(stack)?.let(NexoIds::key)

    override val blocks: CustomBlocks = object : CustomBlocks {
        override fun ids(): Set<Key> = if (isLoaded) NexoBlocks.blockIDs().mapNotNullTo(LinkedHashSet(), NexoIds::key) else emptySet()

        override fun identify(block: Block): Key? = NexoBlocks.customBlockMechanic(block)?.itemID?.let(NexoIds::key)

        override fun place(id: Key, location: Location): SculkResult<Unit> {
            if (!isLoaded) return ItemsNotLoaded(plugin)
            val name = NexoIds.id(id)?.takeIf(NexoBlocks::isCustomBlock) ?: return unknown("Nexo block", id)
            NexoBlocks.place(name, location)
            return SculkResult.success(Unit)
        }

        override fun remove(block: Block): Boolean = NexoBlocks.isCustomBlock(block) && NexoBlocks.remove(block.location)
    }

    override val furniture: CustomFurniture = object : CustomFurniture {
        override fun ids(): Set<Key> =
            if (isLoaded) NexoFurniture.furnitureIDs().mapNotNullTo(LinkedHashSet(), NexoIds::key) else emptySet()

        override fun identify(entity: Entity): Key? = NexoFurniture.furnitureMechanic(entity)?.itemID?.let(NexoIds::key)

        override fun place(id: Key, location: Location): SculkResult<Entity> {
            if (!isLoaded) return ItemsNotLoaded(plugin)
            val name = NexoIds.id(id)?.takeIf(NexoFurniture::isFurniture) ?: return unknown("Nexo furniture", id)
            val placed = NexoFurniture.place(name, location, location.yaw, BlockFace.UP)
                ?: return SculkFailure.InvalidInput("Nexo furniture ${id.asString()}", "a free spot", location.toString())
            return SculkResult.success(placed)
        }

        override fun remove(entity: Entity): Boolean = NexoFurniture.isFurniture(entity) && NexoFurniture.remove(entity)
    }

    private fun unknown(what: String, id: Key) = SculkFailure.InvalidInput(what, "an id $plugin defines", id.asString())
}
