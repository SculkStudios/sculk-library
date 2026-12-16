package studio.sculk.world

import net.kyori.adventure.key.Key
import org.bukkit.World
import org.bukkit.WorldType
import org.bukkit.entity.Entity
import org.bukkit.generator.BiomeProvider
import org.bukkit.generator.ChunkGenerator
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.WorldKey
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.service

/**
 * A plugin's worlds, addressed by key: chunk tickets, region-partitioned block batches, and world
 * creation and unloading. One per plugin, from [Worlds]; everything it holds belongs to
 * [scope] or to the scope a call names, and is released when that scope closes.
 *
 * Thread-safe: call it from any thread of a Sculk scope. Each member states which thread it runs
 * its world work on; the caller always resumes in its own context.
 */
@SculkExperimental
public interface Worlds {
    /** Where tickets and batches belong unless a call names another scope: the runtime's own. */
    public val scope: ResourceScope

    /** The key of every loaded world, the primary world first. Any thread. */
    public fun loaded(): List<WorldKey>

    /**
     * Keeps every chunk of [area] in [world] loaded until the returned ticket closes, which [scope]
     * does when it closes; Paper also drops a plugin's tickets when it disables. The chunks are
     * loaded, and generated if they never were, without blocking a tick, then ticketed on the
     * regions that own them. Overlapping tickets of one plugin are counted, so closing one never
     * unloads a chunk another still holds; a ticket the plugin added through Bukkit itself is left
     * alone. A ticket ends with the world it was taken in: after that world is unloaded it holds
     * nothing, also in a world loaded later under the same key.
     *
     * Fails with [SculkFailure.InvalidInput] for a world that is not loaded or an area larger than
     * [ChunkArea.MAX_TICKET_CHUNKS], and [SculkFailure.OperationFailed] when a chunk cannot be
     * loaded; nothing stays held when it fails. Throws [IllegalStateException] for a closed [scope].
     */
    public suspend fun ticket(world: WorldKey, area: ChunkArea, scope: ResourceScope = this.scope): SculkResult<ChunkTicket>

    /**
     * Starts applying [edits] to [world] and returns at once with the running batch, owned by [scope].
     *
     * The edits are split by chunk and the chunks by owning region: on Folia and Canvas each region
     * section is a part of its own, run on the region that owns it, the parts running in parallel;
     * on Paper all chunks form one part on the main thread. Each chunk is loaded without blocking a
     * tick, held by a ticket while it is edited, and written on the thread that owns it. A part
     * writes at most [BatchOptions.blocksPerTick] blocks a tick, then waits for the next tick.
     * Within a chunk edits apply in the order they were added; across chunks there is no order and
     * nothing is atomic: a cancelled or failed batch leaves what it already wrote. A batch fails once
     * its world is unloaded, and never writes to one loaded later under the same key.
     *
     * Fails at once with [SculkFailure.InvalidInput] for a world that is not loaded or edits outside
     * its height. Throws [IllegalStateException] for a closed [scope] or runtime.
     */
    public fun edit(
        world: WorldKey,
        edits: BlockEdits,
        options: BatchOptions = BatchOptions(),
        scope: ResourceScope = this.scope,
    ): SculkResult<BlockBatch>

    /**
     * Emits the game event [event], such as `minecraft:block_place`, at [x], [y], [z] of [world], as
     * if [source] caused it: sculk sensors, wardens and allays in range react as to vanilla ones, and
     * [onGameEvent] handlers see it. Runs on the region that owns the position; the caller resumes in
     * its own context.
     *
     * Fails with [SculkFailure.InvalidInput] for a world that is not loaded or, on Folia and Canvas, a
     * [source] in another region, and [SculkFailure.UnsupportedCapability] for an event the server's
     * game event registry lacks.
     */
    public suspend fun emitGameEvent(
        event: Key,
        world: WorldKey,
        x: Double,
        y: Double,
        z: Double,
        source: Entity? = null,
    ): SculkResult<Unit>

    /**
     * Runs [handler] for every game event emitted in any world whose key is in [events], or for all of
     * them when [events] is empty, until the returned handle or [scope] closes. Game events are
     * frequent (every step): keep [events] narrow. The handler runs on the thread that emits the
     * event, the region owning its position, and must not suspend or block.
     */
    public fun onGameEvent(events: Set<Key> = emptySet(), scope: ResourceScope = this.scope, handler: (GameEventHeard) -> Unit): SculkHandle

    /**
     * Runs [handler] whenever a sculk sensor or another vibration listener block receives a game event
     * whose key is in [events], or any when [events] is empty, until the returned handle or [scope]
     * closes. The handler runs on the region owning the sensor.
     */
    public fun onVibration(
        events: Set<Key> = emptySet(),
        scope: ResourceScope = this.scope,
        handler: (VibrationReceived) -> Unit,
    ): SculkHandle

    /**
     * Loads the world [spec] describes, creating its files when none exist, and returns its key.
     * A world already loaded under the key is returned as it is. Runs on the global region (the
     * main thread on Paper), where Paper and Canvas create worlds; generating the spawn area takes
     * that thread for as long as the server needs.
     *
     * Fails with [SculkFailure.UnsupportedCapability] on a server that cannot create worlds while
     * running (Folia), [SculkFailure.InvalidInput] for a spec the server refuses, and
     * [SculkFailure.OperationFailed] when the server could not create it.
     */
    public suspend fun create(spec: WorldSpec): SculkResult<WorldKey>

    /**
     * Unloads [world], saving it first when [save] is true. On Canvas through its asynchronous
     * unload, which lets each region finish and save; elsewhere on the global region. The caller
     * resumes once the world is gone or the server refused.
     *
     * Fails with [WorldUnloadRefused] when the server refused (the primary world, players inside,
     * a listener cancelled it), [SculkFailure.UnsupportedCapability] on a server that cannot unload
     * worlds while running (Folia), and [SculkFailure.InvalidInput] for a world that is not loaded.
     */
    public suspend fun unload(world: WorldKey, save: Boolean = true): SculkResult<Unit>
}

/** The [Worlds] of [runtime]'s plugin: the same instance on every call for one runtime. */
@SculkExperimental
public fun Worlds(runtime: PaperRuntime): Worlds = runtime.service(PaperWorlds::class) { PaperWorlds(runtime) }

/** A chunk's position in its world, in chunk coordinates (block coordinates shifted right by 4). */
@SculkExperimental
public data class ChunkPosition(public val x: Int, public val z: Int) {
    override fun toString(): String = "chunk $x, $z"

    @SculkExperimental
    public companion object {
        /** The chunk holding block [blockX], [blockZ]. */
        public fun ofBlock(blockX: Int, blockZ: Int): ChunkPosition = ChunkPosition(blockX shr 4, blockZ shr 4)
    }
}

/** The chunks from [minX], [minZ] to [maxX], [maxZ], both corners included, in chunk coordinates. */
@SculkExperimental
public data class ChunkArea(public val minX: Int, public val minZ: Int, public val maxX: Int, public val maxZ: Int) {
    init {
        require(minX <= maxX && minZ <= maxZ) { "A chunk area's minimum corner is below its maximum, but was $this." }
    }

    /** How many chunks it holds, or [Long.MAX_VALUE] when that does not fit a `Long`. */
    public val size: Long get() = saturatedProduct(span(minX, maxX), span(minZ, maxZ))

    /** Whether it holds [chunk]. */
    public operator fun contains(chunk: ChunkPosition): Boolean = chunk.x in minX..maxX && chunk.z in minZ..maxZ

    /** Every chunk in it, row by row along x. */
    public fun chunks(): List<ChunkPosition> = (minZ..maxZ).flatMap { z -> (minX..maxX).map { x -> ChunkPosition(x, z) } }

    @SculkExperimental
    public companion object {
        /** The most chunks one ticket holds: a 32 by 32 square. */
        public const val MAX_TICKET_CHUNKS: Long = 1024

        /** The single chunk [chunk]. */
        public fun of(chunk: ChunkPosition): ChunkArea = ChunkArea(chunk.x, chunk.z, chunk.x, chunk.z)

        /** The square of chunks [radius] chunks around [center] in every direction. */
        public fun around(center: ChunkPosition, radius: Int): ChunkArea {
            require(radius >= 0) { "A radius is zero or more, but was $radius." }
            return ChunkArea(center.x - radius, center.z - radius, center.x + radius, center.z + radius)
        }

        /** The chunks under the blocks of [box]. */
        public fun under(box: BlockBox): ChunkArea = ChunkArea(box.minX shr 4, box.minZ shr 4, box.maxX shr 4, box.maxZ shr 4)
    }
}

/**
 * Chunks held loaded by a plugin ticket until this closes. Closing is idempotent and thread-safe;
 * it drops Sculk's hold on each chunk from the calling thread, which Paper's ticket store allows
 * on every supported server.
 */
@SculkExperimental
public interface ChunkTicket : SculkHandle {
    public val world: WorldKey

    public val area: ChunkArea

    /** True until the ticket closes. */
    public val isHeld: Boolean
}

/**
 * A world to load or create: its [key], and its Bukkit [name] when that should differ from what the
 * server derives from the key, which only 1.21.11 and before allow: from 26.1 [name] is ignored. The
 * other values only matter when the world is created; an existing world keeps its own. A null [seed]
 * lets the server choose one.
 */
@SculkExperimental
public data class WorldSpec(
    public val key: WorldKey,
    public val name: String? = null,
    public val environment: World.Environment = World.Environment.NORMAL,
    public val type: WorldType = WorldType.NORMAL,
    public val seed: Long? = null,
    public val generateStructures: Boolean = true,
    public val hardcore: Boolean = false,
    public val generator: ChunkGenerator? = null,
    public val biomeProvider: BiomeProvider? = null,
) {
    init {
        require(name == null || name.isNotBlank()) { "A world's name is null or not blank." }
        require(environment != World.Environment.CUSTOM) { "A world is created as NORMAL, NETHER or THE_END; CUSTOM is the server's own." }
    }
}

/** The server refused to unload [world] for [reason]; the world is still loaded. */
@SculkExperimental
public class WorldUnloadRefused(public val world: WorldKey, public val reason: Reason) : SculkFailure() {
    /** Why a server refuses to unload a world. */
    @SculkExperimental
    public enum class Reason(internal val text: String, internal val advice: String) {
        PRIMARY_WORLD("it is the primary world, which stays loaded while the server runs", "Unload a world the server did not start with."),
        PLAYERS_PRESENT("players are in it or joining it", "Move its players to another world first."),
        CANCELLED("a listener cancelled the unload", "Look for a plugin that cancels WorldUnloadEvent."),
        ALREADY_UNLOADING("it is already unloading", "Wait for the unload in progress."),
        SHUTTING_DOWN("the server is shutting down", "Nothing to do: the server unloads every world as it stops."),
        UNKNOWN("the server gave no reason", "Check the server log."),
    }

    override val message: String get() = "The server would not unload $world: ${reason.text}."

    override val hint: String get() = reason.advice
}

/** The world named [world] is not loaded on this server. */
internal fun notLoaded(world: WorldKey): SculkFailure = SculkFailure.InvalidInput(
    "world $world",
    "a loaded world",
    "none loaded under that key",
    "List the loaded worlds with Worlds.loaded().",
)
