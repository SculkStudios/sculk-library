package studio.sculk.world.testing

import kotlinx.coroutines.withContext
import net.kyori.adventure.key.Key
import org.bukkit.block.data.BlockData
import org.bukkit.entity.Entity
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.execution.SectionPosition
import studio.sculk.execution.WorldKey
import studio.sculk.execution.checkOwned
import studio.sculk.world.BatchOptions
import studio.sculk.world.BatchRun
import studio.sculk.world.BlockBatch
import studio.sculk.world.BlockEdits
import studio.sculk.world.BlockEntityEdit
import studio.sculk.world.ChunkAccess
import studio.sculk.world.ChunkArea
import studio.sculk.world.ChunkPosition
import studio.sculk.world.ChunkTicket
import studio.sculk.world.GameEventHeard
import studio.sculk.world.LedgerTicket
import studio.sculk.world.TicketLedger
import studio.sculk.world.VibrationReceived
import studio.sculk.world.WorldLoad
import studio.sculk.world.WorldSpec
import studio.sculk.world.WorldUnloadRefused
import studio.sculk.world.Worlds
import studio.sculk.world.notLoaded
import studio.sculk.world.requireLoaded
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.floor

/** The radius a fake game event carries: a sculk sensor's default range. */
private const val DEFAULT_RADIUS = 8

/**
 * A [Worlds] for tests of code that holds chunks, edits blocks in batches and creates or unloads
 * worlds, without a server. Batches run through the same engine as on a server, in [sculk]: with
 * `FakeExecutor` from `sculk-testkit` behind it, each tick writes at most the batch's budget per
 * part, every write is checked to run in the region context owning its chunk, and closing a batch
 * stops it between ticks. [regionShift] sets the section size parts are split by; null models
 * Paper's single part.
 *
 * It keeps blocks as the [BlockData] objects the code under test passed, and models a world as a
 * key and a height range: no generation, physics, events or entities. A world unloaded and created
 * again starts empty, without the first one's blocks and tickets. A create it is told to refuse
 * fails as on Folia. Thread-safe.
 */
@SculkExperimental
public class FakeWorlds(private val sculk: SculkScope, private val regionShift: Int? = SectionPosition.DEFAULT_SHIFT) : Worlds {
    private inner class FakeWorld(override val key: WorldKey, val minY: Int, val maxY: Int) : WorldLoad {
        val blocks = ConcurrentHashMap<Triple<Int, Int, Int>, BlockData>()
        val blockEntities = ConcurrentHashMap<Triple<Int, Int, Int>, BlockEntityEdit>()
        val loadedChunks: MutableSet<ChunkPosition> = ConcurrentHashMap.newKeySet()

        @Volatile var players = 0

        private val tickets = HashSet<ChunkPosition>()

        override val isLoaded: Boolean get() = worlds[key] === this

        override fun ticket(chunk: ChunkPosition): SculkHandle {
            synchronized(tickets) {
                // Checked where an unload drops the tickets, so none is added to a world already gone.
                requireLoaded()
                if (tickets.add(chunk)) added.incrementAndGet()
            }
            return SculkHandle.once {
                synchronized(tickets) { if (tickets.remove(chunk)) removed.incrementAndGet() }
            }
        }

        /** Drops every ticket, as a server does with the world. */
        fun dropTickets() = synchronized(tickets) {
            removed.addAndGet(tickets.size)
            tickets.clear()
        }
    }

    private val worlds = ConcurrentHashMap<WorldKey, FakeWorld>()
    private val order = CopyOnWriteArrayList<WorldKey>()
    private val added = AtomicInteger()
    private val removed = AtomicInteger()
    private val ledger = TicketLedger()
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
        synchronized(order) {
            if (worlds.putIfAbsent(key, FakeWorld(key, minY, maxY)) == null) order += key
        }
        return this
    }

    /** Puts [count] players in [world], which keeps it from unloading. */
    public fun setPlayers(world: WorldKey, count: Int) {
        requireWorld(world).players = count
    }

    /** The block written at [x], [y], [z] of [world], or null when nothing was. */
    public fun blockAt(world: WorldKey, x: Int, y: Int, z: Int): BlockData? = requireWorld(world).blocks[Triple(x, y, z)]

    /**
     * The block entity edit written with the block at [x], [y], [z] of [world], or null when none was
     * or a later plain write replaced it. The fake keeps the edit as given: it does not check that the
     * block fits it, which only a server can.
     */
    public fun blockEntityAt(world: WorldKey, x: Int, y: Int, z: Int): BlockEntityEdit? = requireWorld(world).blockEntities[Triple(x, y, z)]

    /** How many blocks have been written in [world]. */
    public fun writtenBlocks(world: WorldKey): Int = requireWorld(world).blocks.size

    /** Every chunk of [world] a ticket or a batch loaded. */
    public fun loadedChunks(world: WorldKey): Set<ChunkPosition> = requireWorld(world).loadedChunks.toSet()

    /** The chunks of [world] that hold a plugin ticket now, by how many of Sculk's holds share it; none when it is not loaded. */
    public fun heldChunks(world: WorldKey): Map<ChunkPosition, Int> = worlds[world]?.let(ledger::holds).orEmpty()

    /** How many plugin tickets were added to the platform; equal to [ticketsRemoved] once every hold is released. */
    public val ticketsAdded: Int get() = added.get()

    /** How many plugin tickets were removed from the platform, those an unloaded world took with it included. */
    public val ticketsRemoved: Int get() = removed.get()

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
        val ticket = LedgerTicket(fake, area, ledger, scope)
        try {
            area.chunks().forEach { chunk ->
                fake.loadedChunks += chunk
                ticket.acquire(chunk)
            }
            scope.own(ticket)
        } catch (failure: IllegalStateException) {
            ticket.close()
            if (scope.isClosed) throw failure
            return SculkFailure.OperationFailed("hold $area in $world", failure)
        }
        return SculkResult.success(ticket)
    }

    override fun edit(world: WorldKey, edits: BlockEdits, options: BatchOptions, scope: ResourceScope): SculkResult<BlockBatch> {
        val fake = worlds[world] ?: return notLoaded(world)
        return BatchRun.start(sculk, scope, Access(fake), edits, options, regionShift)
    }

    private val emittedEvents = CopyOnWriteArrayList<FakeGameEvent>()
    private val heardHandlers = CopyOnWriteArrayList<Pair<Set<Key>, (GameEventHeard) -> Unit>>()
    private val vibrationHandlers = CopyOnWriteArrayList<Pair<Set<Key>, (VibrationReceived) -> Unit>>()

    /** Every game event emitted through [emitGameEvent], in order, as its handlers left it. */
    public val emitted: List<GameEventHeard> get() = emittedEvents.toList()

    /**
     * Records the event and runs the [onGameEvent] handlers on the region context owning its position,
     * as a server does. The fake has no game event registry, so it accepts any key; it has no sensors,
     * so drive [onVibration] handlers with [receive].
     */
    override suspend fun emitGameEvent(event: Key, world: WorldKey, x: Double, y: Double, z: Double, source: Entity?): SculkResult<Unit> {
        if (!worlds.containsKey(world)) return notLoaded(world)
        val heard = FakeGameEvent(event, world, x, y, z, source)
        val region = ExecutionContext.Region(world, floor(x).toInt() shr 4, floor(z).toInt() shr 4)
        withContext(sculk.execution.dispatcher(region)) {
            heardHandlers.forEach { (events, handler) -> if (events.isEmpty() || event in events) handler(heard) }
        }
        emittedEvents += heard
        return SculkResult.ok()
    }

    override fun onGameEvent(events: Set<Key>, scope: ResourceScope, handler: (GameEventHeard) -> Unit): SculkHandle =
        register(heardHandlers, events.toSet() to handler, scope)

    override fun onVibration(events: Set<Key>, scope: ResourceScope, handler: (VibrationReceived) -> Unit): SculkHandle =
        register(vibrationHandlers, events.toSet() to handler, scope)

    /**
     * A sensor at block [x], [y], [z] of [world] receives [event] from [source]: runs the [onVibration]
     * handlers on the caller's thread and returns whether one cancelled it.
     */
    public fun receive(event: Key, world: WorldKey, x: Int, y: Int, z: Int, source: Entity? = null): Boolean {
        val received = FakeVibration(event, world, x, y, z, source)
        vibrationHandlers.forEach { (events, handler) -> if (events.isEmpty() || event in events) handler(received) }
        return received.cancelled
    }

    private fun <T> register(handlers: MutableList<T>, entry: T, scope: ResourceScope): SculkHandle {
        check(!scope.isClosed) { "Cannot listen in closed scope '${scope.name}'." }
        handlers += entry
        val registration = AutoCloseable { handlers.remove(entry) }
        scope.own(registration)
        return SculkHandle {
            registration.close()
            scope.release(registration)
        }
    }

    private class FakeGameEvent(
        override val event: Key,
        override val world: WorldKey,
        override val x: Double,
        override val y: Double,
        override val z: Double,
        override val source: Entity?,
    ) : GameEventHeard {
        @Volatile override var radius: Int = DEFAULT_RADIUS

        @Volatile override var cancelled: Boolean = false
    }

    private class FakeVibration(
        override val event: Key,
        override val world: WorldKey,
        override val x: Int,
        override val y: Int,
        override val z: Int,
        override val source: Entity?,
    ) : VibrationReceived {
        @Volatile override var cancelled: Boolean = false
    }

    override suspend fun create(spec: WorldSpec): SculkResult<WorldKey> {
        refuseCreation?.let { reason -> return SculkFailure.UnsupportedCapability("Creating worlds while the server runs", reason) }
        synchronized(order) {
            if (!worlds.containsKey(spec.key)) {
                add(spec.key)
                createdSpecs += spec
            }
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
        // Another unload may already have ended this load and its successor may have the same key.
        synchronized(order) {
            if (worlds.remove(world, fake)) {
                fake.dropTickets()
                order.remove(world)
            }
        }
        return SculkResult.ok()
    }

    private fun requireWorld(world: WorldKey): FakeWorld = requireNotNull(worlds[world]) { "No fake world is loaded as $world." }

    private inner class Access(private val fake: FakeWorld) : ChunkAccess {
        override val world: WorldKey get() = fake.key
        override val minY: Int get() = fake.minY
        override val maxY: Int get() = fake.maxY

        override fun requireLoaded() = fake.requireLoaded()

        override fun prefetch(chunk: ChunkPosition) {
            fake.loadedChunks += chunk
        }

        override suspend fun load(chunk: ChunkPosition) {
            fake.loadedChunks += chunk
        }

        override fun hold(chunk: ChunkPosition) {
            owning(chunk.x, chunk.z, "hold a chunk")
            ledger.acquire(fake, chunk)
        }

        override fun release(chunk: ChunkPosition) = ledger.release(fake, chunk)

        override fun place(x: Int, y: Int, z: Int, block: BlockData, physics: Boolean, entity: BlockEntityEdit?) {
            owning(x shr 4, z shr 4, "write a block")
            check(ChunkPosition.ofBlock(x, z) in ledger.holds(fake)) { "A block was written in a chunk no ticket held." }
            val at = Triple(x, y, z)
            fake.blocks[at] = block
            if (entity == null) fake.blockEntities.remove(at) else fake.blockEntities[at] = entity
        }

        private fun owning(chunkX: Int, chunkZ: Int, what: String) {
            val region = ExecutionContext.Region(world, chunkX, chunkZ)
            sculk.execution.executor.checkOwned(region, "A batch trying to $what")
        }
    }
}
