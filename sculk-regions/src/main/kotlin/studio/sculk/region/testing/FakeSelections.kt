package studio.sculk.region.testing

import org.bukkit.entity.Player
import org.bukkit.inventory.ItemStack
import studio.sculk.ResourceScope
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.WorldKey
import studio.sculk.region.Picking
import studio.sculk.region.Point
import studio.sculk.region.RegionShape
import studio.sculk.region.SelectionMode
import studio.sculk.region.SelectionSettings
import studio.sculk.region.Selections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A [Selections] for tests, without a server: [click] stands in for a player clicking a block with a
 * wand, and selections build up by the same rules a server applies. Wands handed out are recorded in
 * [given]; reading a wand from an item stack is not modelled, so [wandMode] throws
 * [UnsupportedOperationException]. Nothing is drawn.
 *
 * Players are told apart by `uniqueId`, the only member of [Player] the fake reads.
 */
@SculkExperimental
public class FakeSelections(
    override val scope: ResourceScope = ResourceScope.root("fake-selections"),
    settings: SelectionSettings? = null,
) : Selections {
    // The default wand is an item spec, built only when a test asks for the settings.
    override val settings: SelectionSettings by lazy { settings ?: SelectionSettings() }

    private val picking = ConcurrentHashMap<UUID, Picking>()
    private val handedOut = CopyOnWriteArrayList<Pair<UUID, SelectionMode>>()

    init {
        scope.onClose { picking.clear() }
    }

    /** Every wand given, as the player's id and the wand's mode, in order. */
    public val given: List<Pair<UUID, SelectionMode>> get() = handedOut.toList()

    /** [player] clicking the block at [x], [y], [z] of [world] with a [mode] wand: [left] for a left click, else a right click. */
    public fun click(player: Player, world: WorldKey, x: Int, y: Int, z: Int, left: Boolean, mode: SelectionMode = SelectionMode.CUBOID) {
        picking.compute(player.uniqueId) { _, current -> (current ?: Picking.start(mode, world)).click(mode, world, Point(x, y, z), left) }
    }

    override fun giveWand(player: Player, mode: SelectionMode) {
        handedOut += player.uniqueId to mode
    }

    override fun wandMode(stack: ItemStack?): SelectionMode? =
        throw UnsupportedOperationException("FakeSelections does not read item stacks; drive selections with click or select.")

    override fun selection(player: Player): RegionShape? = picking[player.uniqueId]?.shape()

    override fun select(player: Player, shape: RegionShape) {
        picking[player.uniqueId] = Picking.of(shape)
    }

    override fun clear(player: Player) {
        picking.remove(player.uniqueId)
    }
}
