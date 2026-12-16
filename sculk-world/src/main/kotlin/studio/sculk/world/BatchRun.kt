package studio.sculk.world

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.bukkit.block.data.BlockData
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecution
import studio.sculk.execution.SculkScope
import studio.sculk.execution.SectionPosition
import studio.sculk.execution.WorldKey
import studio.sculk.execution.delayTicks
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/** One world's chunks and blocks, as a batch needs them. Implemented over Bukkit and by the fake. */
internal interface ChunkAccess {
    val world: WorldKey

    /** The lowest block y. */
    val minY: Int

    /** One above the highest block y. */
    val maxY: Int

    /** Throws [IllegalStateException] once the world the batch began in was unloaded; any thread. */
    fun requireLoaded()

    /** Starts loading a chunk without waiting for it; any thread. */
    fun prefetch(chunk: ChunkPosition)

    /** Loads, generating if needed, without blocking a tick; any thread. Throws when it cannot. */
    suspend fun load(chunk: ChunkPosition)

    /** Holds the loaded [chunk] with a ticket; on its owner. */
    fun hold(chunk: ChunkPosition)

    /** Lets go of a [hold]; any thread. */
    fun release(chunk: ChunkPosition)

    /** Writes [block] at [x], [y], [z], then [entity] into its block entity when not null; on the owner of its chunk. */
    fun place(x: Int, y: Int, z: Int, block: BlockData, physics: Boolean, entity: BlockEntityEdit?)
}

/**
 * A running block batch. Chunks are grouped into parts by region section on a regionized server and
 * into one part on Paper. Each part walks its chunks, enters the region of each with a dispatcher
 * for that chunk, so ownership is decided per chunk rather than per section, and writes at most the
 * per-tick budget before waiting a tick.
 */
internal class BatchRun private constructor(
    private val access: ChunkAccess,
    private val edits: BlockEdits,
    private val options: BatchOptions,
    private val regionShift: Int?,
    private val planned: Plan?,
) : BlockBatch {
    private val state = MutableStateFlow(BatchProgress(0, edits.volume, 0, planned?.parts?.size ?: 0))
    private val outcome = CompletableDeferred<SculkResult<BatchProgress>>()
    private val closed = AtomicBoolean()

    @Volatile
    private var job: Job? = null

    override val progress: StateFlow<BatchProgress> = state.asStateFlow()

    override suspend fun await(): SculkResult<BatchProgress> = outcome.await()

    override fun close() {
        if (closed.compareAndSet(false, true)) job?.cancel(CancellationException("The block batch was closed."))
    }

    private fun start(scope: SculkScope, owner: ResourceScope) {
        val started = scope.launch {
            val result: SculkResult<BatchProgress> = SculkResult.catching("edit blocks in ${access.world}") {
                // The scope's own context is a tick thread.
                val plan = planned ?: withContext(scope.execution.dispatcher(ExecutionContext.Async)) {
                    plan(edits, regionShift) { ensureActive() }
                }
                state.update { it.copy(parts = plan.parts.size) }
                runParts(scope.execution, plan)
                state.value
            }
            outcome.complete(result)
        }
        job = started
        if (closed.get()) started.cancel()
        val registration = owner.own(this)
        started.invokeOnCompletion { cause ->
            if (cause != null) outcome.complete(BatchCancelled(state.value))
            owner.release(registration)
        }
    }

    // Awaited rather than only joined: a part whose region refused it is cancelled, which a scope counts as done.
    private suspend fun runParts(execution: SculkExecution, plan: Plan) = coroutineScope {
        try {
            plan.parts.map { chunks -> async { runPart(execution, plan, chunks) } }.awaitAll()
        } catch (lost: CancellationException) {
            ensureActive()
            throw IllegalStateException("The server stopped running part of the batch, as when its world is unloaded.", lost)
        }
    }

    private suspend fun runPart(execution: SculkExecution, plan: Plan, chunks: List<ChunkPosition>) {
        val budget = Budget(options.blocksPerTick)
        access.requireLoaded()
        chunks.take(LOOKAHEAD).forEach(access::prefetch)
        chunks.forEachIndexed { index, chunk ->
            access.requireLoaded()
            chunks.getOrNull(index + LOOKAHEAD)?.let(access::prefetch)
            access.load(chunk)
            val region = ExecutionContext.Region(access.world, chunk.x, chunk.z)
            withContext(execution.dispatcher(region)) {
                access.hold(chunk)
                try {
                    writeChunk(chunk, plan.byChunk[chunk] ?: IntArray(0), budget)
                } finally {
                    access.release(chunk)
                }
            }
        }
        state.update { it.copy(partsDone = it.partsDone + 1) }
    }

    // Runs on the chunk's owner; delayTicks resumes through the same region dispatcher, so every
    // slice is written by whichever region owns the chunk at that tick.
    private suspend fun writeChunk(chunk: ChunkPosition, operations: IntArray, budget: Budget): Unit = try {
        val minX = chunk.x shl 4
        val minZ = chunk.z shl 4
        for (index in operations) {
            val operation = edits.operations[index]
            val box = operation.box
            for (y in box.minY..box.maxY) {
                for (z in maxOf(box.minZ, minZ)..minOf(box.maxZ, minZ + 15)) {
                    for (x in maxOf(box.minX, minX)..minOf(box.maxX, minX + 15)) {
                        if (budget.left == 0) {
                            flush(budget)
                            delayTicks(1)
                            access.requireLoaded()
                            budget.left = options.blocksPerTick
                        }
                        access.place(x, y, z, operation.block, options.physics, operation.entity)
                        budget.left--
                        budget.written++
                    }
                }
            }
        }
    } finally {
        flush(budget)
    }

    private fun flush(budget: Budget) {
        val written = budget.written
        if (written == 0L) return
        budget.written = 0
        state.update { it.copy(applied = it.applied + written) }
    }

    private class Budget(var left: Int) {
        var written = 0L
    }

    /** The chunks of each part, and for each chunk the indices of the operations touching it, in order. */
    private class Plan(val parts: List<List<ChunkPosition>>, val byChunk: Map<ChunkPosition, IntArray>)

    companion object {
        /** Chunks a part asks the server to load ahead of the one it is writing. */
        private const val LOOKAHEAD = 4

        /** The most chunks, counted once per edit, split on the calling thread, often a tick's; a larger batch is split off it. */
        internal const val MAX_PLANNED_BY_CALLER = 1024L

        // Bounds both the number of chunk keys and the total number of operation indices in the plan.
        private const val MAX_CHUNK_VISITS = 262_144L

        /**
         * Validates [edits] against [access]'s height, partitions them and starts them in [scope], owned
         * by [owner]. [regionShift] is the section size; null puts every chunk in one part, as on Paper.
         */
        fun start(
            scope: SculkScope,
            owner: ResourceScope,
            access: ChunkAccess,
            edits: BlockEdits,
            options: BatchOptions,
            regionShift: Int?,
        ): SculkResult<BlockBatch> {
            check(!owner.isClosed) { "Cannot start a block batch in closed scope '${owner.name}'." }
            val bounds = edits.bounds
            if (bounds != null && (bounds.minY < access.minY || bounds.maxY >= access.maxY)) {
                return SculkFailure.InvalidInput(
                    "block edits in ${access.world}",
                    "heights from ${access.minY} to ${access.maxY - 1}",
                    "${bounds.minY} to ${bounds.maxY}",
                )
            }
            var visits = 0L
            for (operation in edits.operations) {
                val chunks = ChunkArea.under(operation.box).size
                if (chunks > MAX_CHUNK_VISITS - visits) {
                    return SculkFailure.InvalidInput(
                        "block edits in ${access.world}",
                        "at most $MAX_CHUNK_VISITS chunk visits, counting each edit separately",
                        "at least ${visits + chunks}",
                        "Split the edits into smaller batches.",
                    )
                }
                visits += chunks
            }
            val planned = if (visits <= MAX_PLANNED_BY_CALLER) plan(edits, regionShift) {} else null
            val run = BatchRun(access, edits, options, regionShift, planned)
            run.start(scope, owner)
            return SculkResult.success(run)
        }

        private fun plan(edits: BlockEdits, regionShift: Int?, checkpoint: () -> Unit): Plan {
            val lists = groupByChunk(edits, checkpoint)
            val parts = partition(lists.keys, regionShift, checkpoint)
            checkpoint()
            val byChunk = lists.mapValues { (_, indices) ->
                checkpoint()
                indices.toIntArray()
            }
            return Plan(parts, byChunk)
        }

        internal fun groupByChunk(edits: BlockEdits, checkpoint: () -> Unit): Map<ChunkPosition, List<Int>> {
            val lists = LinkedHashMap<ChunkPosition, MutableList<Int>>()
            edits.operations.forEachIndexed { index, operation ->
                val area = ChunkArea.under(operation.box)
                for (z in area.minZ..area.maxZ) {
                    for (x in area.minX..area.maxX) {
                        checkpoint()
                        lists.getOrPut(ChunkPosition(x, z)) { ArrayList(2) } += index
                    }
                }
            }
            return lists
        }

        /** Chunks grouped by section at [shift], or all in one part; each part ordered for locality. */
        internal fun partition(chunks: Collection<ChunkPosition>, shift: Int?, checkpoint: () -> Unit = {}): List<List<ChunkPosition>> {
            checkpoint()
            if (chunks.isEmpty()) return emptyList()
            val rows = compareBy<ChunkPosition>({ it.z }, { it.x })
            val order = if (shift == null) {
                compareBy<ChunkPosition>({ it.z shr SECTION_ORDER }, { it.x shr SECTION_ORDER }).then(rows)
            } else {
                rows
            }
            var comparisons = 0
            val ordered = chunks.sortedWith { a, b ->
                if (++comparisons % 1024 == 0) checkpoint()
                order.compare(a, b)
            }
            checkpoint()
            if (shift == null) return listOf(ordered)
            return ordered.groupBy {
                checkpoint()
                SectionPosition.ofChunk(it.x, it.z, shift)
            }.values.toList()
        }

        // Paper has no regions; ordering its single part by 16-chunk squares keeps nearby chunks together.
        private const val SECTION_ORDER = SectionPosition.DEFAULT_SHIFT
    }
}
