package studio.sculk.craftengine

import net.kyori.adventure.key.Key
import net.momirealms.craftengine.bukkit.api.CraftEngineBlocks
import net.momirealms.craftengine.bukkit.api.CraftEngineFurniture
import net.momirealms.craftengine.bukkit.api.CraftEngineItems
import net.momirealms.craftengine.bukkit.api.event.CraftEngineReloadEvent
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
import studio.sculk.item.CustomFurniture
import studio.sculk.item.CustomItemSource
import studio.sculk.item.ItemLoadSignal
import studio.sculk.item.ItemsNotLoaded
import studio.sculk.paper.PaperRuntime
import net.momirealms.craftengine.core.util.Key as CraftKey

/** The [CustomItemSource] over CraftEngine's Bukkit API; loaded by name only once CraftEngine's classes are present. */
internal class CraftEngineAdapter(runtime: PaperRuntime) : CustomItemSource {
    private val signal = ItemLoadSignal()

    override val plugin: String = "CraftEngine"
    override val namespace: String = CraftEngineIds.NAMESPACE
    override val ownNamespaces: Boolean = true
    override val isLoaded: Boolean get() = signal.isLoaded

    init {
        runtime.events.listen(CraftEngineReloadEvent::class, EventPriority.MONITOR) { signal.loaded() }
        // CraftEngine may have loaded before this plugin asked; its loaded items stand in for a flag.
        if (CraftEngineItems.loadedItems().isNotEmpty()) signal.loaded()
    }

    override fun ids(): Set<Key> = if (isLoaded) keys(CraftEngineItems.loadedItems().keys) else emptySet()

    override fun onLoad(scope: SculkScope, action: () -> Unit): SculkHandle = signal.onLoad(scope, action)

    override fun create(id: Key, amount: Int): ItemStack? {
        if (!isLoaded || !CraftEngineIds.custom(id)) return null
        return CraftEngineItems.byId(craft(id))?.buildBukkitItem()?.apply { this.amount = amount }
    }

    override fun identify(stack: ItemStack): Key? = CraftEngineItems.getCustomItemId(stack)?.let(::sculk)

    override val blocks: CustomBlocks = object : CustomBlocks {
        override fun ids(): Set<Key> = if (isLoaded) keys(CraftEngineBlocks.loadedBlocks().keys) else emptySet()

        override fun identify(block: Block): Key? = CraftEngineBlocks.getCustomBlockState(block)?.owner()?.value()?.id()?.let(::sculk)

        override fun place(id: Key, location: Location): SculkResult<Unit> {
            if (!isLoaded) return ItemsNotLoaded(plugin)
            if (!CraftEngineIds.custom(id) || CraftEngineBlocks.byId(craft(id)) == null) return unknown("CraftEngine block", id)
            if (!CraftEngineBlocks.place(location, craft(id), false)) {
                return SculkFailure.InvalidInput("CraftEngine block ${id.asString()}", "a spot it can be placed in", location.toString())
            }
            return SculkResult.success(Unit)
        }

        override fun remove(block: Block): Boolean = CraftEngineBlocks.isCustomBlock(block) && CraftEngineBlocks.remove(block)
    }

    override val furniture: CustomFurniture = object : CustomFurniture {
        override fun ids(): Set<Key> = if (isLoaded) keys(CraftEngineFurniture.loadedFurniture().keys) else emptySet()

        // A piece of furniture is several entities; any of them identifies it.
        override fun identify(entity: Entity): Key? = (
            CraftEngineFurniture.getLoadedFurnitureByMetaEntity(entity)
                ?: CraftEngineFurniture.getLoadedFurnitureByCollider(entity)
                ?: CraftEngineFurniture.getLoadedFurnitureBySeat(entity)
            )?.id()?.let(::sculk)

        override fun place(id: Key, location: Location): SculkResult<Entity> {
            if (!isLoaded) return ItemsNotLoaded(plugin)
            if (!CraftEngineIds.custom(id) || CraftEngineFurniture.byId(craft(id)) == null) return unknown("CraftEngine furniture", id)
            val placed = CraftEngineFurniture.place(location, craft(id))?.bukkitEntity()
                ?: return SculkFailure.InvalidInput(
                    "CraftEngine furniture ${id.asString()}",
                    "a spot it can be placed in",
                    location.toString(),
                )
            return SculkResult.success(placed)
        }

        override fun remove(entity: Entity): Boolean = CraftEngineFurniture.isFurniture(entity) && CraftEngineFurniture.remove(entity)
    }

    private fun craft(id: Key): CraftKey = CraftKey.of(id.namespace(), id.value())

    private fun sculk(id: CraftKey): Key? = CraftEngineIds.key(id.namespace(), id.value())

    private fun keys(ids: Collection<CraftKey>): Set<Key> = ids.mapNotNullTo(LinkedHashSet(), ::sculk)

    private fun unknown(what: String, id: Key) = SculkFailure.InvalidInput(what, "an id $plugin defines", id.asString())
}
