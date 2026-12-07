package studio.sculk.world.testing

import org.bukkit.block.data.BlockData
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.execution.SectionPosition
import studio.sculk.execution.WorldKey
import studio.sculk.world.BatchOptions
import studio.sculk.world.BatchRun
import studio.sculk.world.BlockBatch
import studio.sculk.world.BlockEdits
import studio.sculk.world.ChunkAccess
import studio.sculk.world.ChunkArea
import studio.sculk.world.ChunkPosition
import studio.sculk.world.ChunkTicket
import studio.sculk.world.LedgerTicket
import studio.sculk.world.TicketLedger
import studio.sculk.world.TicketStore
import studio.sculk.world.WorldSpec
import studio.sculk.world.WorldUnloadRefused
import studio.sculk.world.Worlds
import studio.sculk.world.notLoaded
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * A [Worlds] for tests of code that holds chunks, edits blocks in batches and creates or unloads
 * worlds, without a server. Batches run through the same engine as on a server, in [sculk]: with
 * `FakeExecutor` from `sculk-testkit` behind it, each tick writes at most the batch's budget per
 * part, every write is checked to run in the region context owning its chunk, and closing a batch
 * stops it between ticks. [regionShift] sets the section size parts are split by; null models
 * Paper's single part.
 *
 * It keeps blocks as the [BlockData] objects the code under test passed, and models a world as a
 * key and a height range: no generation, physics, events or entities. A create it is told to refuse
 * fails as on Folia. Thread-safe.
 */
@SculkExperimental
public class FakeWorlds(private val sculk: SculkScope, private val regionShift: Int? = SectionPosition.DEFAULT_SHIFT) : Worlds {
    private class FakeWorld(val minY: Int, val maxY: Int) {
        val blocks = ConcurrentHashMap<Triple<Int, Int, Int>, BlockData>()
        val loadedChunks: MutableSet<ChunkPosition> = ConcurrentHashMap.newKeySet()

        @Volatile var players = 0
    }

    private val worlds = ConcurrentHashMap<WorldKey, FakeWorld>()
    private val order = CopyOnWriteArrayList<WorldKey>()
    private val tickets = FakeTickets()
    private val ledger = TicketLedger(tickets)
    private val createdSpecs = CopyOnWriteArrayList<WorldSpec>()

    /** When not null, [create] fails with `SculkFailure.UnsupportedCapability` for this reason, as Folia does. */
    @Volatile
    public var refuseCreation: String? = null

    /** When true, [unload] fails as if a listener cancelled `WorldUnloadEvent`. */
    @Volatile
    public var cancelUnloads: Boolean = false

    override val scope: ResourceScope get() = sculk.resources

    /** Every spec [create] made a world from, in order. */
    public val created: List<WorldSpec> get() = createdSpecs.toList()

    /** Loads a world under [key] with blocks from [minY] up to, not including, [maxY]. The first world added is the primary one. */
    public fun add(key: WorldKey, minY: Int = -64, maxY: Int = 320): FakeWorlds {
        require(minY < maxY) { "A world's lowest block is below its height, but was $minY to $maxY." }
        if (worlds.putIfAbsent(key, FakeWorld(minY, maxY)) == null) order += key
        return this
    }

    /** Puts [count] players in [world], which keeps it from unloading. */
    public fun setPlayers(world: WorldKey, count: Int) {
        requireWorld(world).players = count
    }

    /** The block written at [x], [y], [z] of [world], or null when nothing was. */
    public fun blockAt(world: WorldKey, x: Int, y: Int, z: Int): BlockData? = requireWorld(world).blocks[Triple(x, y, z)]

    /** How many blocks have been written in [world]. */
    public fun writtenBlocks(world: WorldKey): Int = requireWorld(world).blocks.size

    /** Every chunk of [world] a ticket or a batch loaded. */
    public fun loadedChunks(world: WorldKey): Set<ChunkPosition> = requireWorld(world).loadedChunks.toSet()

    /** The chunks of [world] that hold a plugin ticket now, by how many of Sculk's holds share it. */
    public fun heldChunks(world: WorldKey): Map<ChunkPosition, Int> = ledger.holds(world)

    /** How many plugin tickets were added to the platform; equal to [ticketsRemoved] once every hold is released. */
    public val ticketsAdded: Int get() = tickets.added.get()

    /** How many plugin tickets were removed from the platform. */
    public val ticketsRemoved: Int get() = tickets.removed.get()

    override fun loaded(): List<WorldKey> = order.toList()

    override suspend fun ticket(world: WorldKey, area: ChunkArea, scope: ResourceScope): SculkResult<ChunkTicket> {
        check(!scope.isClosed) { "Cannot hold chunks for closed scope '${scope.name}'." }
        if (area.size > ChunkArea.MAX_TICKET_CHUNKS) {
            return SculkFailure.InvalidInput(
                "chunk ticket",
                "at most ${ChunkArea.MAX_TICKET_CHUNKS} chunks",
                "${area.size} chunks in $area",
            )
        }
        val fake = worlds[world] ?: return notLoaded(world)
        val ticket = LedgerTicket(world, area, ledger)
        area.chunks().forEach { chunk ->
            fake.loadedChunks += chunk
            ticket.acquire(chunk)
        }
        scope.own(ticket)
        return SculkResult.success(ticket)
    }

    override fun edit(world: WorldKey, edits: BlockEdits, options: BatchOptions, scope: ResourceScope): SculkResult<BlockBatch> {
        val fake = worlds[world] ?: return notLoaded(world)
        return BatchRun.start(sculk, scope, Access(world, fake), edits, options, regionShift)
    }

    override suspend fun create(spec: WorldSpec): SculkResult<WorldKey> {
        refuseCreation?.let { reason -> return SculkFailure.UnsupportedCapability("Creating worlds while the server runs", reason) }
        if (!worlds.containsKey(spec.key)) {
            add(spec.key)
            createdSpecs += spec
        }
        return SculkResult.success(spec.key)
    }

    override suspend fun unload(world: WorldKey, save: Boolean): SculkResult<Unit> {
        val fake = worlds[world] ?: return notLoaded(world)
        val reason = when {
            order.firstOrNull() == world -> WorldUnloadRefused.Reason.PRIMARY_WORLD
            fake.players > 0 -> WorldUnloadRefused.Reason.PLAYERS_PRESENT
            cancelUnloads -> WorldUnloadRefused.Reason.CANCELLED
            else -> null
        }
        if (reason != null) return WorldUnloadRefused(world, reason)
        worlds.remove(world)
        order.remove(world)
        return SculkResult.ok()
    }

    private fun requireWorld(world: WorldKey): FakeWorld = requireNotNull(worlds[world]) { "No fake world is loaded as $world." }

    private inner class Access(override val world: WorldKey, private val fake: FakeWorld) : ChunkAccess {
        override val minY: Int get() = fake.minY
        override val maxY: Int get() = fake.maxY

        override fun prefetch(chunk: ChunkPosition) {
            fake.loadedChunks += chunk
        }

        override suspend fun load(chunk: ChunkPosition) {
            fake.loadedChunks += chunk
        }

        override fun hold(chunk: ChunkPosition) {
            owning(chunk.x, chunk.z, "hold a chunk")
            ledger.acquire(world, chunk)
        }

        override fun release(chunk: ChunkPosition) = ledger.release(world, chunk)

        override fun place(x: Int, y: Int, z: Int, block: BlockData, physics: Boolean) {
            owning(x shr 4, z shr 4, "write a block")
            check(ChunkPosition.ofBlock(x, z) in ledger.holds(world)) { "A block was written in a chunk no ticket held." }
            fake.blocks[Triple(x, y, z)] = block
        }

        private fun owning(chunkX: Int, chunkZ: Int, what: String) {
            val region = ExecutionContext.Region(world, chunkX, chunkZ)
            check(sculk.execution.executor.owns(region)) { "A batch tried to $what in $region without owning it." }
        }
    }

    private class FakeTickets : TicketStore {
        val added = AtomicInteger()
        val removed = AtomicInteger()

        override fun add(world: WorldKey, chunk: ChunkPosition): Boolean {
            added.incrementAndGet()
            return true
        }

        override fun remove(world: WorldKey, chunk: ChunkPosition) {
            removed.incrementAndGet()
        }
    }
}
