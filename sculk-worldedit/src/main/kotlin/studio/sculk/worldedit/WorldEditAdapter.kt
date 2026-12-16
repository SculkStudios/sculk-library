package studio.sculk.worldedit

import com.sk89q.worldedit.IncompleteRegionException
import com.sk89q.worldedit.WorldEdit
import com.sk89q.worldedit.bukkit.BukkitAdapter
import com.sk89q.worldedit.extent.clipboard.BlockArrayClipboard
import com.sk89q.worldedit.extent.clipboard.Clipboard
import com.sk89q.worldedit.extent.clipboard.io.BuiltInClipboardFormat
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormats
import com.sk89q.worldedit.function.operation.ForwardExtentCopy
import com.sk89q.worldedit.function.operation.Operations
import com.sk89q.worldedit.math.BlockVector3
import com.sk89q.worldedit.math.transform.AffineTransform
import com.sk89q.worldedit.regions.CuboidRegion
import com.sk89q.worldedit.regions.selector.CuboidRegionSelector
import com.sk89q.worldedit.session.ClipboardHolder
import kotlinx.coroutines.withContext
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.block.data.BlockData
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.WorldKey
import studio.sculk.flatMap
import studio.sculk.paper.PaperRuntime
import studio.sculk.region.Cuboid
import java.nio.file.Files
import java.nio.file.Path

/** The [WorldEditBridge] over the WorldEdit API; loaded by name only once WorldEdit's classes are present. */
internal class WorldEditAdapter(private val runtime: PaperRuntime, override val engine: WorldEditEngine) : WorldEditBridge {
    private val worldEdit: WorldEdit = WorldEdit.getInstance()

    override fun selection(player: Player): Cuboid? {
        val session = worldEdit.sessionManager.get(BukkitAdapter.adapt(player))
        val world = session.selectionWorld ?: return null
        val region = try {
            session.getSelection(world)
        } catch (incomplete: IncompleteRegionException) {
            return null
        }
        val min = region.minimumPoint
        val max = region.maximumPoint
        return Cuboid(key(BukkitAdapter.adapt(world)), min.x(), min.y(), min.z(), max.x(), max.y(), max.z())
    }

    override fun select(player: Player, cuboid: Cuboid): SculkResult<Unit> {
        val world = world(cuboid.world) ?: return notLoaded(cuboid.world)
        val adapted = BukkitAdapter.adapt(world)
        val session = worldEdit.sessionManager.get(BukkitAdapter.adapt(player))
        session.setRegionSelector(adapted, CuboidRegionSelector(adapted, min(cuboid), max(cuboid)))
        return SculkResult.success(Unit)
    }

    override suspend fun load(path: Path): SculkResult<Schematic> =
        withContext<SculkResult<Schematic>>(dispatcher(ExecutionContext.Async)) {
            if (!Files.isRegularFile(path)) return@withContext SculkFailure.InvalidInput("schematic", "a file", path.toString())
            // findByPath replaces this in WorldEdit 7.4, but FastAsyncWorldEdit 2.16 has only findByFile.
            @Suppress("DEPRECATION")
            val format = ClipboardFormats.findByFile(path.toFile())
                ?: return@withContext SculkFailure.InvalidInput("schematic $path", "a format ${engine.label} reads", "an unknown format")
            attempt("read the schematic $path") {
                val clipboard = Files.newInputStream(path).use { input -> format.getReader(input).use { it.read() } }
                SculkResult.success(WorldEditSchematic(clipboard))
            }
        }

    override suspend fun save(schematic: Schematic, path: Path): SculkResult<Unit> {
        val clipboard = clipboardOf(schematic) ?: return foreign()
        return withContext(dispatcher(ExecutionContext.Async)) {
            attempt("write the schematic $path") {
                path.toAbsolutePath().parent?.let(Files::createDirectories)
                Files.newOutputStream(path).use { output ->
                    BuiltInClipboardFormat.SPONGE_V3_SCHEMATIC.getWriter(output).use { it.write(clipboard) }
                }
                SculkResult.success(Unit)
            }
        }
    }

    override suspend fun copy(cuboid: Cuboid): SculkResult<Schematic> {
        val world = world(cuboid.world) ?: return notLoaded(cuboid.world)
        return edit(world, cuboid, "copy $cuboid") {
            val adapted = BukkitAdapter.adapt(world)
            val region = CuboidRegion(adapted, min(cuboid), max(cuboid))
            val clipboard = BlockArrayClipboard(region)
            clipboard.origin = region.minimumPoint
            worldEdit.newEditSession(adapted).use { session ->
                val copy = ForwardExtentCopy(session, region, clipboard, region.minimumPoint)
                copy.isCopyingEntities = false
                Operations.complete(copy)
            }
            SculkResult.success(WorldEditSchematic(clipboard))
        }
    }

    override suspend fun paste(schematic: Schematic, at: Location, options: PasteOptions): SculkResult<EditResult> {
        val clipboard = clipboardOf(schematic) ?: return foreign()
        val world = at.world ?: return SculkFailure.InvalidInput("paste location", "a location in a world", at.toString())
        // Read once: a Location can change while the paste waits for its thread, and the blocks must land in the box checked.
        val target = BlockVector3.at(at.blockX, at.blockY, at.blockZ)
        val origin = clipboard.origin
        val low = clipboard.region.minimumPoint
        val high = clipboard.region.maximumPoint
        val bounds = PasteBounds.of(
            key(world),
            intArrayOf(low.x() - origin.x(), low.y() - origin.y(), low.z() - origin.z()),
            intArrayOf(high.x() - origin.x(), high.y() - origin.y(), high.z() - origin.z()),
            options.quarterTurns,
            target.x(),
            target.y(),
            target.z(),
        )
        return edit(world, bounds, "paste a schematic at $bounds") {
            val holder = ClipboardHolder(clipboard)
            if (options.quarterTurns != 0) holder.transform = AffineTransform().rotateY(-90.0 * options.quarterTurns)
            val session = worldEdit.newEditSession(BukkitAdapter.adapt(world))
            session.use {
                val operation = holder.createPaste(session)
                    .to(target)
                    .ignoreAirBlocks(options.ignoreAir)
                    .copyEntities(options.entities)
                    .build()
                Operations.complete(operation)
            }
            // Counted after closing, which flushes the session's queued writes.
            SculkResult.success(EditResult(session.blockChangeCount, bounds))
        }
    }

    override suspend fun fill(cuboid: Cuboid, block: BlockData): SculkResult<EditResult> {
        val world = world(cuboid.world) ?: return notLoaded(cuboid.world)
        val state = BukkitAdapter.adapt(block)
        return edit(world, cuboid, "fill $cuboid") {
            val adapted = BukkitAdapter.adapt(world)
            val session = worldEdit.newEditSession(adapted)
            session.use { session.setBlocks(CuboidRegion(adapted, min(cuboid), max(cuboid)), state) }
            SculkResult.success(EditResult(session.blockChangeCount, cuboid))
        }
    }

    /**
     * Runs [work] where the engine may edit [bounds]: `Async` under FastAsyncWorldEdit, otherwise the
     * region owning the box's minimum corner, refusing a box that region does not wholly own.
     */
    private suspend fun <T> edit(world: World, bounds: Cuboid, operation: String, work: () -> SculkResult<T>): SculkResult<T> {
        if (engine == WorldEditEngine.FAST_ASYNC_WORLDEDIT) {
            return withContext(dispatcher(ExecutionContext.Async)) { attempt(operation, work) }
        }
        val corner = ExecutionContext.Region.ofBlock(bounds.world, bounds.minX, bounds.minZ)
        return withContext(dispatcher(corner)) {
            // Folia's WorldEdit drops writes outside the current region; Paper owns every chunk on the main thread.
            if (!Bukkit.isOwnedByCurrentRegion(world, bounds.minX shr 4, bounds.minZ shr 4, bounds.maxX shr 4, bounds.maxZ shr 4)) {
                SculkFailure.UnsupportedCapability(
                    "A WorldEdit edit across regions",
                    "WorldEdit on Folia writes only blocks the current region owns, and $bounds spans more than one",
                    "Split the edit into parts that each fit one region, or install FastAsyncWorldEdit where it is supported.",
                )
            } else {
                attempt(operation, work)
            }
        }
    }

    private inline fun <T> attempt(operation: String, work: () -> SculkResult<T>): SculkResult<T> =
        SculkResult.catching(operation, work).flatMap { it }

    private fun dispatcher(context: ExecutionContext) = runtime.scope.execution.dispatcher(context)

    private fun clipboardOf(schematic: Schematic): Clipboard? = (schematic as? WorldEditSchematic)?.clipboard

    private fun foreign(): SculkFailure =
        SculkFailure.InvalidInput("schematic", "one this ${engine.label} loaded or copied", "a schematic from elsewhere")

    private fun notLoaded(world: WorldKey): SculkFailure = SculkFailure.InvalidInput("cuboid world", "a loaded world", world.value)

    private fun world(key: WorldKey): World? = NamespacedKey.fromString(key.value)?.let(Bukkit::getWorld)

    private fun key(world: World): WorldKey = WorldKey(world.key.asString())

    private fun min(cuboid: Cuboid): BlockVector3 = BlockVector3.at(cuboid.minX, cuboid.minY, cuboid.minZ)

    private fun max(cuboid: Cuboid): BlockVector3 = BlockVector3.at(cuboid.maxX, cuboid.maxY, cuboid.maxZ)
}

/** A WorldEdit clipboard behind the engine-neutral [Schematic]. */
internal class WorldEditSchematic(val clipboard: Clipboard) : Schematic {
    override val width: Int get() = clipboard.dimensions.x()
    override val height: Int get() = clipboard.dimensions.y()
    override val length: Int get() = clipboard.dimensions.z()
}
