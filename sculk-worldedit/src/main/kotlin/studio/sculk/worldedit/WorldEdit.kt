package studio.sculk.worldedit

import org.bukkit.Location
import org.bukkit.block.data.BlockData
import org.bukkit.entity.Player
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.WorldKey
import studio.sculk.integration.IntegrationLoader
import studio.sculk.paper.PaperIntegrationHost
import studio.sculk.paper.PaperRuntime
import studio.sculk.region.Cuboid
import java.nio.file.Path

/**
 * WorldEdit, or FastAsyncWorldEdit, reached through the WorldEdit API: player selections,
 * schematics and large edits. Get one with [worldEdit].
 *
 * Threading. Reading a schematic file and writing one run on `Async`. An edit ([copy], [paste],
 * [fill]) runs where the engine allows: on `Async` under FastAsyncWorldEdit, which queues its own
 * world writes; under WorldEdit on the thread owning the edit's blocks, the main thread on Paper and
 * the owning region on Folia. WorldEdit on Folia writes only blocks the current region owns, so an
 * edit whose blocks span more than one region fails with `SculkFailure.UnsupportedCapability`
 * instead of being applied in part. Every suspending call resumes the caller in its own context.
 */
@SculkExperimental
public interface WorldEditBridge {
    /** Which implementation of the API the server runs. */
    public val engine: WorldEditEngine

    /**
     * The bounding box of [player]'s current selection, or null when they have none or it is
     * incomplete. A non-cuboid selection (polygon, sphere) gives the box around it. Any thread.
     */
    public fun selection(player: Player): Cuboid?

    /** Sets [player]'s selection to [cuboid]. An `SculkFailure.InvalidInput` when its world is not loaded. Any thread. */
    public fun select(player: Player, cuboid: Cuboid): SculkResult<Unit>

    /**
     * Reads the schematic at [path] in any format the engine knows (`.schem`, `.schematic`, ...).
     * An `SculkFailure.InvalidInput` for a missing file or an unknown format, an
     * `SculkFailure.OperationFailed` when it cannot be read.
     */
    public suspend fun load(path: Path): SculkResult<Schematic>

    /** Writes [schematic] to [path] as a Sponge v3 `.schem`, creating its folders. */
    public suspend fun save(schematic: Schematic, path: Path): SculkResult<Unit>

    /** Copies the blocks of [cuboid] into a schematic whose origin is its minimum corner. */
    public suspend fun copy(cuboid: Cuboid): SculkResult<Schematic>

    /**
     * Pastes [schematic] with its origin at [at], turned by [options]. An `SculkFailure.InvalidInput`
     * for a location without a world or a schematic another engine made.
     */
    public suspend fun paste(schematic: Schematic, at: Location, options: PasteOptions = PasteOptions()): SculkResult<EditResult>

    /** Sets every block of [cuboid] to [block]. */
    public suspend fun fill(cuboid: Cuboid, block: BlockData): SculkResult<EditResult>
}

/** The implementation of the WorldEdit API a server runs. */
@SculkExperimental
public enum class WorldEditEngine(public val label: String) {
    WORLDEDIT("WorldEdit"),

    /** FastAsyncWorldEdit: the same API, with edits queued off the tick. */
    FAST_ASYNC_WORLDEDIT("FastAsyncWorldEdit"),
}

/**
 * Blocks held in memory, from a file or a [copy][WorldEditBridge.copy]. Its size is the box around
 * its blocks; pasting puts its origin where asked.
 */
@SculkExperimental
public interface Schematic {
    /** Along x. */
    public val width: Int

    /** Along y. */
    public val height: Int

    /** Along z. */
    public val length: Int
}

/**
 * How to paste: [quarterTurns] clockwise turns seen from above (0 to 3), whether air in the schematic
 * clears the world ([ignoreAir] false) or leaves it ([ignoreAir] true), and whether entities come too.
 */
@SculkExperimental
public data class PasteOptions(
    public val quarterTurns: Int = 0,
    public val ignoreAir: Boolean = false,
    public val entities: Boolean = false,
) {
    init {
        require(quarterTurns in 0..3) { "A paste turns 0 to 3 quarter turns, but was $quarterTurns." }
    }
}

/** What an edit did: how many blocks it changed and the box it could have touched. */
@SculkExperimental
public data class EditResult(public val blocksChanged: Int, public val bounds: Cuboid)

/**
 * WorldEdit or FastAsyncWorldEdit, when either is installed and enabled; otherwise a
 * `SculkFailure.MissingIntegration`. List WorldEdit under `softdepend` (FastAsyncWorldEdit provides
 * that name) and shade this module, never WorldEdit: it is GPL-3.0.
 */
@SculkExperimental
public fun worldEdit(runtime: PaperRuntime): SculkResult<WorldEditBridge> {
    val anchor = WorldEditBridge::class.java
    val fast = IntegrationLoader.present("com.fastasyncworldedit.core.Fawe", anchor)
    val engine = if (fast) WorldEditEngine.FAST_ASYNC_WORLDEDIT else WorldEditEngine.WORLDEDIT
    return IntegrationLoader.load(
        integration = "WorldEdit",
        probe = "com.sk89q.worldedit.WorldEdit",
        anchor = anchor,
        adapter = "WorldEditAdapter",
        type = WorldEditBridge::class.java,
        plugins = if (fast) listOf("FastAsyncWorldEdit", "WorldEdit") else listOf("WorldEdit", "FastAsyncWorldEdit"),
        host = PaperIntegrationHost,
        arguments = listOf(PaperRuntime::class.java to runtime, WorldEditEngine::class.java to engine),
    )
}

/** Where a schematic lands: its blocks relative to its origin, turned, then moved to the paste point. */
internal object PasteBounds {
    /**
     * The box a schematic covers when its origin is pasted at [x], [y], [z] in [world], given the
     * offsets of its minimum and maximum corners from its origin. A clockwise quarter turn maps
     * east (+x) to south (+z), as WorldEdit's `rotateY(-90)` does.
     */
    fun of(world: WorldKey, min: IntArray, max: IntArray, turns: Int, x: Int, y: Int, z: Int): Cuboid {
        val corners = listOf(min[0] to min[2], min[0] to max[2], max[0] to min[2], max[0] to max[2]).map { (cx, cz) -> turn(cx, cz, turns) }
        return Cuboid(
            world,
            x + corners.minOf { it.first },
            y + min[1],
            z + corners.minOf { it.second },
            x + corners.maxOf { it.first },
            y + max[1],
            z + corners.maxOf { it.second },
        )
    }

    private fun turn(x: Int, z: Int, turns: Int): Pair<Int, Int> = when (turns) {
        0 -> x to z
        1 -> -z to x
        2 -> -x to -z
        else -> z to -x
    }
}
