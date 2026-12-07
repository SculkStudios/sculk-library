package studio.sculk.worldedit

import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.block.data.BlockData
import org.bukkit.entity.Player
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.WorldKey
import studio.sculk.paper.PaperRuntime
import java.nio.file.Path

/**
 * WorldEdit, or FastAsyncWorldEdit, reached through the WorldEdit API (ADR-0040): player selections,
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

/** The blocks from the minimum to the maximum corner of a world, both included. */
@SculkExperimental
public data class Cuboid(
    public val world: WorldKey,
    public val minX: Int,
    public val minY: Int,
    public val minZ: Int,
    public val maxX: Int,
    public val maxY: Int,
    public val maxZ: Int,
) {
    init {
        require(minX <= maxX && minY <= maxY && minZ <= maxZ) { "A cuboid's minimum corner is below its maximum, but was $this." }
    }

    /** How many blocks it holds. */
    public val volume: Long get() = (maxX - minX + 1L) * (maxY - minY + 1L) * (maxZ - minZ + 1L)

    @SculkExperimental
    public companion object {
        /** The cuboid with corners [a] and [b], in any order. Throws for corners in different worlds or none. */
        public fun between(a: Location, b: Location): Cuboid {
            val world = requireNotNull(a.world) { "A cuboid's corner needs a world: $a" }
            require(world == b.world) { "A cuboid's corners are in one world: $a, $b" }
            return Cuboid(
                WorldKey(world.key.asString()),
                minOf(a.blockX, b.blockX),
                minOf(a.blockY, b.blockY),
                minOf(a.blockZ, b.blockZ),
                maxOf(a.blockX, b.blockX),
                maxOf(a.blockY, b.blockY),
                maxOf(a.blockZ, b.blockZ),
            )
        }
    }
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
    val loader = WorldEditBridge::class.java.classLoader
    if (!present("com.sk89q.worldedit.WorldEdit", loader)) return SculkFailure.MissingIntegration("WorldEdit")
    val plugins = Bukkit.getPluginManager()
    if (!plugins.isPluginEnabled("WorldEdit") && !plugins.isPluginEnabled("FastAsyncWorldEdit")) {
        return SculkFailure.MissingIntegration(
            "WorldEdit",
            "List WorldEdit under softdepend in plugin.yml so it enables first, and shade this module into the plugin.",
        )
    }
    val engine = if (present(
            "com.fastasyncworldedit.core.Fawe",
            loader,
        )
    ) {
        WorldEditEngine.FAST_ASYNC_WORLDEDIT
    } else {
        WorldEditEngine.WORLDEDIT
    }
    val bridge = Class.forName("${WorldEditBridge::class.java.packageName}.WorldEditAdapter", true, loader)
        .getDeclaredConstructor(PaperRuntime::class.java, WorldEditEngine::class.java)
        .newInstance(runtime, engine)
    return SculkResult.success(bridge as WorldEditBridge)
}

private fun present(name: String, loader: ClassLoader): Boolean = try {
    Class.forName(name, false, loader)
    true
} catch (missing: ClassNotFoundException) {
    false
} catch (missing: LinkageError) {
    false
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
