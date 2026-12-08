package studio.sculk.worldedit.testing

import org.bukkit.Location
import org.bukkit.block.data.BlockData
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.WorldKey
import studio.sculk.worldedit.Cuboid
import studio.sculk.worldedit.EditResult
import studio.sculk.worldedit.PasteBounds
import studio.sculk.worldedit.PasteOptions
import studio.sculk.worldedit.Schematic
import studio.sculk.worldedit.WorldEditBridge
import studio.sculk.worldedit.WorldEditEngine
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A [WorldEditBridge] for tests. It keeps selections, schematic files and edits in memory and
 * changes no world: every edit is recorded in [edits] and reports every block of its box as changed.
 *
 * Files are what a test puts in [files] or [save] wrote. With [regionWidth] set, the fake behaves as
 * WorldEdit on Folia: an edit whose box spans more than one square of that many blocks fails with
 * `SculkFailure.UnsupportedCapability`. A paste location without a world lands in [world]. Thread-safe.
 */
@SculkExperimental
public class FakeWorldEdit(
    override val engine: WorldEditEngine = WorldEditEngine.WORLDEDIT,
    private val regionWidth: Int? = null,
    public val world: WorldKey = WorldKey("minecraft:overworld"),
) : WorldEditBridge {
    private val selections = ConcurrentHashMap<UUID, Cuboid>()
    private val recorded = CopyOnWriteArrayList<Edit>()

    /** Schematic files by path. */
    public val files: MutableMap<Path, Schematic> = ConcurrentHashMap()

    /** Every edit, in order. */
    public val edits: List<Edit> get() = recorded.toList()

    /** One edit the fake recorded: what it was, and its box. */
    @SculkExperimental
    public data class Edit(val kind: String, val bounds: Cuboid)

    /** A schematic of the given size whose origin is its minimum corner. */
    @SculkExperimental
    public data class FakeSchematic(override val width: Int, override val height: Int, override val length: Int) : Schematic

    /** The selection of the player [id], or null when they have none. */
    public fun selection(id: UUID): Cuboid? = selections[id]

    /** Selects [cuboid] for the player [id], or clears it with null. */
    public fun select(id: UUID, cuboid: Cuboid?) {
        if (cuboid == null) selections.remove(id) else selections[id] = cuboid
    }

    override fun selection(player: Player): Cuboid? = selection(player.uniqueId)

    override fun select(player: Player, cuboid: Cuboid): SculkResult<Unit> {
        select(player.uniqueId, cuboid)
        return SculkResult.success(Unit)
    }

    override suspend fun load(path: Path): SculkResult<Schematic> =
        files[path]?.let { SculkResult.success(it) } ?: SculkFailure.InvalidInput("schematic", "a file", path.toString())

    override suspend fun save(schematic: Schematic, path: Path): SculkResult<Unit> {
        files[path] = schematic
        return SculkResult.success(Unit)
    }

    override suspend fun copy(cuboid: Cuboid): SculkResult<Schematic> = edit("copy", cuboid) {
        FakeSchematic(cuboid.maxX - cuboid.minX + 1, cuboid.maxY - cuboid.minY + 1, cuboid.maxZ - cuboid.minZ + 1)
    }

    override suspend fun paste(schematic: Schematic, at: Location, options: PasteOptions): SculkResult<EditResult> {
        val target = at.world?.let { WorldKey(it.key.asString()) } ?: world
        val max = intArrayOf(schematic.width - 1, schematic.height - 1, schematic.length - 1)
        val bounds = PasteBounds.of(target, intArrayOf(0, 0, 0), max, options.quarterTurns, at.blockX, at.blockY, at.blockZ)
        return edit("paste", bounds) { EditResult(bounds.volume.toInt(), bounds) }
    }

    override suspend fun fill(cuboid: Cuboid, block: BlockData): SculkResult<EditResult> =
        edit("fill", cuboid) { EditResult(cuboid.volume.toInt(), cuboid) }

    private fun <T> edit(kind: String, bounds: Cuboid, result: () -> T): SculkResult<T> {
        val width = regionWidth
        if (width != null &&
            (
                Math.floorDiv(bounds.minX, width) != Math.floorDiv(bounds.maxX, width) ||
                    Math.floorDiv(bounds.minZ, width) != Math.floorDiv(bounds.maxZ, width)
                )
        ) {
            return SculkFailure.UnsupportedCapability("A WorldEdit edit across regions", "$bounds spans more than one region")
        }
        recorded += Edit(kind, bounds)
        return SculkResult.success(result())
    }
}
