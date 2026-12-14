package studio.sculk.world

import kotlinx.coroutines.suspendCancellableCoroutine
import org.bukkit.Bukkit
import org.bukkit.FluidCollisionMode
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.block.Block
import org.bukkit.block.BlockFace
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.util.RayTraceResult
import org.bukkit.util.Vector
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.EntityResult
import studio.sculk.execution.WrongContextException
import studio.sculk.paper.withEntity
import studio.sculk.paper.withRegion
import java.util.concurrent.CompletableFuture
import java.util.function.Predicate
import kotlin.coroutines.resume

/** What a ray stops at. */
@SculkExperimental
public enum class RayTargets {
    BLOCKS,
    ENTITIES,

    /** Whichever it meets first. */
    BLOCKS_AND_ENTITIES,
}

/**
 * How a ray travels: what it stops at, whether fluids stop it, whether it passes through passable
 * blocks (grass, open doors), and how wide it is when it looks for entities ([raySize] grows every
 * entity's box by that many blocks). The filters choose which blocks and entities may stop it; they
 * run on the thread tracing the ray, which owns what they are handed.
 */
@SculkExperimental
public data class RayOptions(
    public val targets: RayTargets = RayTargets.BLOCKS_AND_ENTITIES,
    public val fluids: FluidCollisionMode = FluidCollisionMode.NEVER,
    public val ignorePassableBlocks: Boolean = false,
    public val raySize: Double = 0.0,
    public val entityFilter: ((Entity) -> Boolean)? = null,
    public val blockFilter: ((Block) -> Boolean)? = null,
) {
    init {
        require(raySize.isFinite() && raySize >= 0) { "A ray's size is zero or more, but was $raySize." }
    }
}

/**
 * Where a ray ended. A hit's `x`, `y`, `z` is the exact point it struck. The [Block] and [Entity] it
 * carries are live server objects: read them only on the thread that owns them, inside
 * `withRegion` or `withEntity`, as everything in the world.
 */
@SculkExperimental
public sealed interface RayResult {
    /** The ray reached its full length without stopping. */
    @SculkExperimental
    public data object Miss : RayResult

    /** The ray struck [block] on its [face]. */
    @SculkExperimental
    public class BlockHit(
        public val block: Block,
        public val face: BlockFace?,
        public val x: Double,
        public val y: Double,
        public val z: Double,
    ) : RayResult {
        // Reads only the position: the block's type may be read only on its region's thread.
        override fun toString(): String = "BlockHit(${block.x}, ${block.y}, ${block.z} on $face)"
    }

    /** The ray struck [entity], on [face] of its box when the server knows it. */
    @SculkExperimental
    public class EntityHit(
        public val entity: Entity,
        public val face: BlockFace?,
        public val x: Double,
        public val y: Double,
        public val z: Double,
    ) : RayResult {
        override fun toString(): String = "EntityHit(${entity.type} ${entity.uniqueId} at $x, $y, $z)"
    }
}

/**
 * Ray tracing through blocks and entities on the thread that owns the ray. A trace reads
 * every chunk the ray crosses, so it runs on the region owning them all: the main thread on Paper,
 * and on Folia and Canvas the region of the start, which must also own every other chunk the ray
 * crosses. Those chunks are loaded first without blocking a tick; Bukkit's own ray trace would
 * load them synchronously.
 */
@SculkExperimental
public object RayTraces {
    /** The longest ray, in blocks; long enough for any view distance, short enough to load few chunks. */
    public const val MAX_DISTANCE: Double = 512.0

    private const val ATTEMPTS = 3

    /**
     * Traces from [start] along [direction] for up to [maxDistance] blocks, from any thread of a
     * Sculk scope, on the region owning [start]; the caller resumes in its own context.
     *
     * Fails with [SculkFailure.InvalidInput] for a start without a world or not finite, a zero
     * direction or a distance outside `(0, MAX_DISTANCE]`, and [SculkFailure.UnsupportedCapability]
     * on Folia and Canvas when the ray crosses chunks owned by more than one region: trace shorter
     * rays, or from where the target is.
     */
    public suspend fun trace(
        start: Location,
        direction: Vector,
        maxDistance: Double,
        options: RayOptions = RayOptions(),
    ): SculkResult<RayResult> {
        val ray = Ray.of(start, direction, maxDistance) ?: return invalid(start, direction, maxDistance)
        repeat(ATTEMPTS) {
            loadAndTrace(ray, options)?.let { return it }
            withRegion(ray.start) { attempt(ray, options) }?.let { return it }
        }
        return SculkFailure.OperationFailed(
            "trace a ray from ${ray.start.blockX}, ${ray.start.blockY}, ${ray.start.blockZ}",
            IllegalStateException("the chunks along it unloaded again before every one was loaded at once"),
        )
    }

    /**
     * Loads the ray's chunks and traces in the completion of the last load, on the thread that
     * completed it, while every chunk is still loaded: nothing holds chunks loaded this way, and
     * they may unload by the next tick. Null when that thread does not own the whole ray.
     */
    private suspend fun loadAndTrace(ray: Ray, options: RayOptions): SculkResult<RayResult>? = suspendCancellableCoroutine { continuation ->
        val loads = ray.chunks.map { ray.world.getChunkAtAsync(it.x, it.z, true) }
        CompletableFuture.allOf(*loads.toTypedArray()).whenComplete { _, failure ->
            val result = when {
                failure != null -> SculkFailure.OperationFailed("load the chunks along a ray", failure)
                !Bukkit.isOwnedByCurrentRegion(ray.start) -> null
                else -> attempt(ray, options)
            }
            continuation.resume(result)
        }
    }

    /**
     * Traces from [entity]'s eyes along where it looks, as [trace] does, skipping [entity] itself.
     * [SculkFailure.InvalidInput] when the entity was removed before its eyes could be read.
     * Call from a coroutine on any thread: the eyes are read on [entity]'s own thread and the ray traced as
     * [trace] traces it.
     */
    public suspend fun fromEyes(entity: LivingEntity, maxDistance: Double, options: RayOptions = RayOptions()): SculkResult<RayResult> {
        val eyes = withEntity(entity) { entity.eyeLocation }
        val start = (eyes as? EntityResult.Ran)?.value
            ?: return SculkFailure.InvalidInput("ray from ${entity.type}", "an entity still in the world", "one that was removed")
        val self = entity.uniqueId
        val skipSelf = options.copy(entityFilter = { other -> other.uniqueId != self && options.entityFilter?.invoke(other) != false })
        return trace(start, start.direction, maxDistance, skipSelf)
    }

    /**
     * As [trace], on the calling thread, which must own every chunk the ray crosses; elsewhere this
     * throws [IllegalStateException]. Fails as [trace] does, and with [SculkFailure.InvalidInput]
     * when a chunk on the way is not loaded, rather than loading it during the tick.
     */
    public fun traceNow(
        start: Location,
        direction: Vector,
        maxDistance: Double,
        options: RayOptions = RayOptions(),
    ): SculkResult<RayResult> {
        val ray = Ray.of(start, direction, maxDistance) ?: return invalid(start, direction, maxDistance)
        if (!Bukkit.isOwnedByCurrentRegion(start)) {
            throw WrongContextException(
                "Tracing a ray",
                "the thread owning its start; call the suspending trace, or wrap the call in withRegion",
            )
        }
        return traceNow(ray, options)
    }

    private fun traceNow(ray: Ray, options: RayOptions): SculkResult<RayResult> {
        val area = ray.area
        if (!Bukkit.isOwnedByCurrentRegion(ray.world, area.minX, area.minZ, area.maxX, area.maxZ)) {
            return SculkFailure.UnsupportedCapability(
                "A ray across region boundaries",
                "the chunks from ${area.minX}, ${area.minZ} to ${area.maxX}, ${area.maxZ} are not all owned by one region",
                "Trace a shorter ray, or start it nearer the target.",
            )
        }
        ray.chunks.firstOrNull { !ray.world.isChunkLoaded(it.x, it.z) }?.let { unloaded ->
            return SculkFailure.InvalidInput(
                "ray",
                "loaded chunks along its path",
                "$unloaded unloaded",
                "Use RayTraces.trace, which loads them.",
            )
        }
        return SculkResult.success(toResult(cast(ray, options)))
    }

    /** The trace, a refusal when the ray crosses regions, or null when a chunk on the way is not loaded. On the start's owner. */
    private fun attempt(ray: Ray, options: RayOptions): SculkResult<RayResult>? {
        if (ray.chunks.any { !ray.world.isChunkLoaded(it.x, it.z) }) return null
        return traceNow(ray, options)
    }

    private fun cast(ray: Ray, options: RayOptions): RayTraceResult? {
        val entities = options.entityFilter?.let { filter -> Predicate<Entity> { filter(it) } }
        val blocks = options.blockFilter?.let { filter -> Predicate<Block> { filter(it) } }
        return when (options.targets) {
            RayTargets.BLOCKS -> ray.world.rayTraceBlocks(
                ray.start,
                ray.direction,
                ray.distance,
                options.fluids,
                options.ignorePassableBlocks,
                blocks,
            )

            RayTargets.ENTITIES -> ray.world.rayTraceEntities(ray.start, ray.direction, ray.distance, options.raySize, entities)

            RayTargets.BLOCKS_AND_ENTITIES -> ray.world.rayTrace(
                ray.start,
                ray.direction,
                ray.distance,
                options.fluids,
                options.ignorePassableBlocks,
                options.raySize,
                entities,
                blocks,
            )
        }
    }

    private fun toResult(hit: RayTraceResult?): RayResult {
        if (hit == null) return RayResult.Miss
        val at = hit.hitPosition
        hit.hitEntity?.let { return RayResult.EntityHit(it, hit.hitBlockFace, at.x, at.y, at.z) }
        hit.hitBlock?.let { return RayResult.BlockHit(it, hit.hitBlockFace, at.x, at.y, at.z) }
        return RayResult.Miss
    }

    private fun invalid(start: Location, direction: Vector, maxDistance: Double): SculkFailure = SculkFailure.InvalidInput(
        "ray",
        "a start in a world, a non-zero direction and a distance up to $MAX_DISTANCE",
        "start $start, direction $direction, distance $maxDistance",
    )
}

/** A validated ray and the chunks it may read. */
internal class Ray private constructor(val world: World, val start: Location, val direction: Vector, val distance: Double) {
    /** Every chunk within half a block of the ray's line, which covers every block the ray can step into. */
    val chunks: List<ChunkPosition> = RayChunks.along(start.x, start.z, direction.x, direction.z, distance)

    val area: ChunkArea = ChunkArea(chunks.minOf { it.x }, chunks.minOf { it.z }, chunks.maxOf { it.x }, chunks.maxOf { it.z })

    companion object {
        fun of(start: Location, direction: Vector, maxDistance: Double): Ray? {
            val world = start.world ?: return null
            val finite = start.x.isFinite() && start.y.isFinite() && start.z.isFinite()
            val length = direction.length()
            if (!finite || !length.isFinite() || length == 0.0 || !(maxDistance > 0 && maxDistance <= RayTraces.MAX_DISTANCE)) return null
            return Ray(world, start.clone(), direction.clone().normalize(), maxDistance)
        }
    }
}

/** The chunk columns a straight ray passes through or near. */
internal object RayChunks {
    private const val STEP = 0.25
    private const val MARGIN = 0.5

    /** Chunks within [MARGIN] blocks of the segment from [x], [z] along [dx], [dz] (normalised in 3D) for [distance]. */
    fun along(x: Double, z: Double, dx: Double, dz: Double, distance: Double): List<ChunkPosition> {
        val found = LinkedHashSet<ChunkPosition>()
        val steps = (distance / STEP).toInt() + 1
        for (step in 0..steps) {
            val t = minOf(step * STEP, distance)
            val px = x + dx * t
            val pz = z + dz * t
            for (ox in doubleArrayOf(-MARGIN, MARGIN)) {
                for (oz in doubleArrayOf(-MARGIN, MARGIN)) {
                    found += ChunkPosition.ofBlock(Math.floor(px + ox).toInt(), Math.floor(pz + oz).toInt())
                }
            }
        }
        return found.toList()
    }
}
