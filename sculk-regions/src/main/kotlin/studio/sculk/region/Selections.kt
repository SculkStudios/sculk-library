package studio.sculk.region

import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.block.Block
import org.bukkit.entity.Player
import org.bukkit.event.Event
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.block.BlockBreakEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.inventory.EquipmentSlot
import org.bukkit.inventory.ItemStack
import studio.sculk.ResourceScope
import studio.sculk.annotation.SculkExperimental
import studio.sculk.effect.Effects
import studio.sculk.effect.Emitter
import studio.sculk.effect.EmitterSpec
import studio.sculk.effect.Origin
import studio.sculk.effect.ParticleSpec
import studio.sculk.effect.Shape
import studio.sculk.effect.Vec3d
import studio.sculk.effect.Viewers
import studio.sculk.effect.emitter
import studio.sculk.execution.WorldKey
import studio.sculk.getOrNull
import studio.sculk.item.Inventories
import studio.sculk.item.ItemSpec
import studio.sculk.item.item
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.requireOwner
import studio.sculk.paper.requireSameOption
import studio.sculk.paper.service
import studio.sculk.pdc.PdcCodec
import studio.sculk.pdc.PdcKey
import studio.sculk.pdc.read
import studio.sculk.pdc.write
import studio.sculk.text.Text
import studio.sculk.world.WorldKeys
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.sqrt

/** How a wand selects: two corners of a cuboid, or the corners of a polygon. */
@SculkExperimental
public enum class SelectionMode {
    /** Left-click a block for one corner, right-click another for the opposite corner. */
    CUBOID,

    /**
     * Left-click a block to start again from it, right-click blocks to add corners; three make a
     * polygon. Its height runs from the lowest to the highest block clicked.
     */
    POLYGON,
}

/**
 * How [Selections] look. [wand] is the item handed out, marked as a wand when given, so any item
 * spec works. [message] is sent after each click with the unparsed placeholders `<point>` (1 or 2 for
 * a corner, the corner count for a polygon), `<x>`, `<y>`, `<z>` and `<size>` (the blocks selected,
 * or `-`); null sends nothing. The outline is drawn with [outline], or a green dust when it is null,
 * unless [showOutline] is false.
 */
@SculkExperimental
public class SelectionSettings(
    public val wand: ItemSpec = defaultWand(),
    public val message: String? = DEFAULT_MESSAGE,
    public val showOutline: Boolean = true,
    public val outline: ParticleSpec? = null,
) {
    @SculkExperimental
    public companion object {
        public const val DEFAULT_MESSAGE: String = "<primary>Point <point></primary> <muted>at <x>, <y>, <z> · <size> blocks"

        /** A blaze rod named "Region wand" that says how to use it. */
        public fun defaultWand(): ItemSpec = item(Material.BLAZE_ROD) {
            name = "<primary>Region wand"
            lore("<muted>Left-click: first corner", "<muted>Right-click: next corner")
            glint = true
        }
    }
}

/**
 * Areas chosen in game with a wand, for commands that create arenas, zones or claims. A player holding
 * the wand clicks blocks, sees the selection outlined in particles that only they see, and a command
 * reads the result with [selection].
 *
 * Thread-safe: [selection], [select] and [clear] may be called from any thread; [giveWand] touches
 * the player's inventory and runs on the player's thread. A selection is forgotten when its player
 * leaves or the scope closes.
 */
@SculkExperimental
public interface Selections {
    /** The scope the wand listener and the outlines belong to. */
    public val scope: ResourceScope

    public val settings: SelectionSettings

    /**
     * Gives [player] a wand that selects in [mode], dropping it at their feet when the inventory is
     * full. Needs the player's thread, as every inventory change does.
     */
    public fun giveWand(player: Player, mode: SelectionMode = SelectionMode.CUBOID)

    /** Which mode [stack] selects in when it is one of these wands, or null when it is not. */
    public fun wandMode(stack: ItemStack?): SelectionMode?

    /**
     * What [player] has selected: a [Cuboid] once both corners are set, a [Polygon] from its third
     * corner, or what [select] set; null while the selection is incomplete or empty.
     */
    public fun selection(player: Player): RegionShape?

    /** Sets [player]'s selection to [shape], outlining it, as for editing a region that already exists. */
    public fun select(player: Player, shape: RegionShape)

    /** Forgets [player]'s selection and stops its outline. */
    public fun clear(player: Player)
}

/**
 * The [Selections] of [runtime]'s plugin: made on the first call, the same instance on every later one,
 * closed with the runtime. A later call naming different settings throws [IllegalStateException].
 */
@SculkExperimental
public fun Selections(runtime: PaperRuntime, settings: SelectionSettings? = null): Selections {
    val selections = runtime.service(PaperSelections::class) { PaperSelections(runtime, settings ?: SelectionSettings()) }
    requireSameOption("Selections", "settings", settings, selections.settings)
    return selections
}

/** A clicked block. */
internal class Point(val x: Int, val y: Int, val z: Int)

/**
 * What a player has clicked so far, or a shape set for them; immutable, replaced whole. A cuboid keeps
 * its two corners apart, so either may be set first; a polygon keeps its corners in click order.
 */
internal class Picking private constructor(
    val mode: SelectionMode,
    val world: WorldKey,
    val first: Point?,
    val second: Point?,
    val corners: List<Point>,
    val chosen: RegionShape?,
) {
    /** The points clicked, for an outline of an incomplete selection. */
    val points: List<Point> get() = if (mode == SelectionMode.CUBOID) listOfNotNull(first, second) else corners

    /** The selection these clicks make, or null while incomplete. */
    fun shape(): RegionShape? {
        chosen?.let { return it }
        return when (mode) {
            SelectionMode.CUBOID -> {
                val a = first ?: return null
                val b = second ?: return null
                Cuboid.between(world, a.x, a.y, a.z, b.x, b.y, b.z)
            }

            SelectionMode.POLYGON -> if (corners.size >= 3) {
                Polygon(world, corners.map { ColumnPosition(it.x, it.z) }, corners.minOf { it.y }, corners.maxOf { it.y })
            } else {
                null
            }
        }
    }

    /** The clicks after clicking [point] of [world] with a [mode] wand, [left] for a left click. A new mode or world starts over. */
    fun click(mode: SelectionMode, world: WorldKey, point: Point, left: Boolean): Picking {
        val kept = if (mode != this.mode || world != this.world || chosen != null) start(mode, world) else this
        return when (mode) {
            SelectionMode.CUBOID -> if (left) kept.copy(first = point) else kept.copy(second = point)

            SelectionMode.POLYGON -> when {
                left -> kept.copy(corners = listOf(point))
                kept.corners.size >= Polygon.MAX_POINTS -> kept
                else -> kept.copy(corners = kept.corners + point)
            }
        }
    }

    private fun copy(first: Point? = this.first, second: Point? = this.second, corners: List<Point> = this.corners): Picking =
        Picking(mode, world, first, second, corners, null)

    companion object {
        fun start(mode: SelectionMode, world: WorldKey): Picking = Picking(mode, world, null, null, emptyList(), null)

        fun of(shape: RegionShape): Picking =
            Picking(if (shape is Polygon) SelectionMode.POLYGON else SelectionMode.CUBOID, shape.world, null, null, emptyList(), shape)
    }
}

/** The outline of [shape] as points relative to its bounds' minimum corner, at most [Shape.MAX_POINTS]. */
internal fun outline(shape: RegionShape): List<Vec3d> {
    val box = shape.bounds
    val origin = Vec3d(box.minX.toDouble(), box.minY.toDouble(), box.minZ.toDouble())
    val bottom = box.minY.toDouble()
    val top = box.maxY + 1.0
    // Block edges, so a one-block selection is outlined around that block.
    val corners: List<Pair<Double, Double>> = if (shape is Polygon) {
        shape.points.map { it.x + 0.5 to it.z + 0.5 }
    } else {
        listOf(box.minX to box.minZ, box.maxX + 1 to box.minZ, box.maxX + 1 to box.maxZ + 1, box.minX to box.maxZ + 1).map { (x, z) ->
            x.toDouble() to z.toDouble()
        }
    }
    val edges = ArrayList<Pair<Vec3d, Vec3d>>()
    corners.forEachIndexed { index, (x, z) ->
        val (nextX, nextZ) = corners[(index + 1) % corners.size]
        edges += Vec3d(x, bottom, z) to Vec3d(nextX, bottom, nextZ)
        edges += Vec3d(x, top, z) to Vec3d(nextX, top, nextZ)
        edges += Vec3d(x, bottom, z) to Vec3d(x, top, z)
    }
    val length = edges.sumOf { (a, b) -> b.minus(a).length }
    // Two points a block reads as a line; a large selection thins out to stay within one emitter's points.
    val density = minOf(2.0, (Shape.MAX_POINTS - edges.size) / length.coerceAtLeast(1.0))
    return edges.flatMap { (a, b) ->
        val steps = maxOf(1, ceil(b.minus(a).length * density).toInt())
        (0 until steps).map { step -> a.plus(b.minus(a).times(step.toDouble() / steps)).minus(origin) }
    }
}

/** [Selections] on Paper, Folia and Canvas: clicks arrive on the clicking player's thread. */
internal class PaperSelections(private val runtime: PaperRuntime, override val settings: SelectionSettings) : Selections {
    override val scope: ResourceScope = runtime.scope.resources

    private val wandKey = PdcKey(NamespacedKey(runtime.plugin, "region_wand"), PdcCodec.STRING)
    private val picking = ConcurrentHashMap<UUID, Picking>()
    private val outlines = ConcurrentHashMap<UUID, Emitter>()
    private val effects by lazy { Effects(runtime) }
    private val particle by lazy { settings.outline ?: ParticleSpec.dust(Color.fromRGB(0x2C, 0xB6, 0x7D)) }

    private val listener = object : Listener {
        @EventHandler(priority = EventPriority.LOW)
        fun onInteract(event: PlayerInteractEvent) {
            if (event.hand != EquipmentSlot.HAND) return
            val mode = wandMode(event.item) ?: return
            val first = when (event.action) {
                Action.LEFT_CLICK_BLOCK -> true
                Action.RIGHT_CLICK_BLOCK -> false
                else -> return
            }
            val block = event.clickedBlock ?: return
            event.setUseInteractedBlock(Event.Result.DENY)
            event.setUseItemInHand(Event.Result.DENY)
            click(event.player, mode, block, first)
        }

        // Creative players break a block with the first click, before the interaction is refused.
        @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
        fun onBreak(event: BlockBreakEvent) {
            if (wandMode(event.player.inventory.itemInMainHand) != null) event.isCancelled = true
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onQuit(event: PlayerQuitEvent) {
            forget(event.player.uniqueId)
        }
    }

    init {
        runtime.plugin.server.pluginManager.registerEvents(listener, runtime.plugin)
        scope.onClose {
            HandlerList.unregisterAll(listener)
            picking.keys.toList().forEach(::forget)
        }
    }

    override fun giveWand(player: Player, mode: SelectionMode) {
        runtime.threads.requireOwner(player, "Selections.giveWand")
        val stack = settings.wand.create()
        stack.write(wandKey, mode.name.lowercase(Locale.ROOT))
        Inventories.give(player, stack)
    }

    override fun wandMode(stack: ItemStack?): SelectionMode? {
        if (stack == null || stack.isEmpty) return null
        val mode = stack.read(wandKey).getOrNull() ?: return null
        return SelectionMode.entries.firstOrNull { it.name.lowercase(Locale.ROOT) == mode }
    }

    override fun selection(player: Player): RegionShape? = picking[player.uniqueId]?.shape()

    override fun select(player: Player, shape: RegionShape) {
        val chosen = Picking.of(shape)
        picking[player.uniqueId] = chosen
        show(player, chosen)
    }

    override fun clear(player: Player): Unit = forget(player.uniqueId)

    private fun click(player: Player, mode: SelectionMode, block: Block, left: Boolean) {
        val world = WorldKey(block.world.key.asString())
        val point = Point(block.x, block.y, block.z)
        val next =
            picking.compute(player.uniqueId) { _, current -> (current ?: Picking.start(mode, world)).click(mode, world, point, left) }
        show(player, next)
        val template = settings.message ?: return
        val size = next?.shape()?.volume?.toString() ?: "-"
        val number = if (mode == SelectionMode.CUBOID) (if (left) 1 else 2) else next?.corners?.size ?: 0
        player.sendMessage(Text.DEFAULT.render(template, "point" to number, "x" to block.x, "y" to block.y, "z" to block.z, "size" to size))
    }

    private fun show(player: Player, picked: Picking?) {
        outlines.remove(player.uniqueId)?.close()
        if (!settings.showOutline || picked == null) return
        val shape = picked.shape() ?: picked.points.takeIf { it.isNotEmpty() }?.let { points ->
            Cuboid(
                picked.world,
                points.minOf { it.x },
                points.minOf { it.y },
                points.minOf { it.z },
                points.maxOf { it.x },
                points.maxOf { it.y },
                points.maxOf { it.z },
            )
        } ?: return
        val world = WorldKeys.world(shape.world) ?: return
        val box = shape.bounds
        val corner = Location(world, box.minX.toDouble(), box.minY.toDouble(), box.minZ.toDouble())
        val reach = sqrt(box.volumeSpan()) + 48.0
        val spec = emitter(Shape.of(outline(shape)), particle) {
            periodTicks = OUTLINE_PERIOD_TICKS
            range = reach.coerceAtMost(EmitterSpec.MAX_RANGE)
        }
        outlines[player.uniqueId] = effects.emit(spec, Origin.at(corner), Viewers.only(player))
    }

    private fun forget(player: UUID) {
        picking.remove(player)
        outlines.remove(player)?.close()
    }

    private fun Cuboid.volumeSpan(): Double {
        val x = (maxX - minX + 1.0)
        val y = (maxY - minY + 1.0)
        val z = (maxZ - minZ + 1.0)
        return x * x + y * y + z * z
    }

    private companion object {
        const val OUTLINE_PERIOD_TICKS = 10
    }
}
