package studio.sculk.world

import kotlinx.coroutines.flow.StateFlow
import org.bukkit.block.data.BlockData
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental

/** The blocks from the minimum to the maximum corner, both included, in block coordinates of one world. */
@SculkExperimental
public data class BlockBox(
    public val minX: Int,
    public val minY: Int,
    public val minZ: Int,
    public val maxX: Int,
    public val maxY: Int,
    public val maxZ: Int,
) {
    init {
        require(minX <= maxX && minY <= maxY && minZ <= maxZ) { "A box's minimum corner is below its maximum, but was $this." }
    }

    /** How many blocks it holds, or [Long.MAX_VALUE] when that does not fit a `Long`. */
    public val volume: Long get() = saturatedProduct(saturatedProduct(span(minX, maxX), span(minY, maxY)), span(minZ, maxZ))

    @SculkExperimental
    public companion object {
        /** The box with corners [x1], [y1], [z1] and [x2], [y2], [z2], in any order. */
        public fun between(x1: Int, y1: Int, z1: Int, x2: Int, y2: Int, z2: Int): BlockBox =
            BlockBox(minOf(x1, x2), minOf(y1, y2), minOf(z1, z2), maxOf(x1, x2), maxOf(y1, y2), maxOf(z1, z2))

        /** The single block at [x], [y], [z]. */
        public fun of(x: Int, y: Int, z: Int): BlockBox = BlockBox(x, y, z, x, y, z)
    }
}

/**
 * Block changes for [Worlds.edit]: single blocks and filled boxes, in the order they were added.
 * Immutable. Each fill stores one box. [Worlds.edit] refuses more than 262,144 chunk visits with
 * [SculkFailure.InvalidInput] before planning. Each edit counts every chunk it touches once, even
 * when another edit touches the same chunk.
 */
@SculkExperimental
public class BlockEdits private constructor(internal val operations: List<Operation>) {
    /** How many block writes it makes, counting a block written twice twice, or [Long.MAX_VALUE] when that does not fit a `Long`. */
    public val volume: Long = operations.fold(0L) { sum, operation -> sum + minOf(operation.box.volume, Long.MAX_VALUE - sum) }

    /** The box around every change, or null when there are none. */
    public val bounds: BlockBox? = operations.takeIf { it.isNotEmpty() }?.let { all ->
        BlockBox(
            all.minOf { it.box.minX },
            all.minOf { it.box.minY },
            all.minOf { it.box.minZ },
            all.maxOf { it.box.maxX },
            all.maxOf { it.box.maxY },
            all.maxOf { it.box.maxZ },
        )
    }

    internal class Operation(val box: BlockBox, val block: BlockData, val entity: BlockEntityEdit? = null)

    /** Every block entity edit with the block it goes with, in order. */
    internal val blockEntities: List<Operation> get() = operations.filter { it.entity != null }

    /** Collects edits in order. Not thread-safe; [build] copies what it holds. */
    @SculkExperimental
    public class Builder {
        private val operations = ArrayList<Operation>()

        /** Sets the block at [x], [y], [z] to [block]. */
        public fun set(x: Int, y: Int, z: Int, block: BlockData): Builder = fill(BlockBox.of(x, y, z), block)

        /**
         * Sets the block at [x], [y], [z] to [block] and writes [entity] into its block entity in the
         * same step, such as a sign's text or a spawner's mob. [Worlds.edit] refuses the batch when
         * [block] is not the kind of block [entity] fits.
         */
        public fun set(x: Int, y: Int, z: Int, block: BlockData, entity: BlockEntityEdit): Builder {
            operations += Operation(BlockBox.of(x, y, z), block, entity)
            return this
        }

        /** Sets every block of [box] to [block]. */
        public fun fill(box: BlockBox, block: BlockData): Builder {
            operations += Operation(box, block)
            return this
        }

        /** The edits added so far, applied in order. */
        public fun build(): BlockEdits = BlockEdits(operations.toList())
    }

    @SculkExperimental
    public companion object {
        /** The edits [build] adds, in order. */
        public fun of(build: Builder.() -> Unit): BlockEdits = Builder().apply(build).build()

        /** Every block of [box] set to [block]. */
        public fun fill(box: BlockBox, block: BlockData): BlockEdits = Builder().fill(box, block).build()
    }
}

/**
 * How a batch runs: at most [blocksPerTick] block writes per part each tick, and whether each write
 * updates its neighbours ([physics]: falling sand falls, water flows) or only sets the block.
 */
@SculkExperimental
public data class BatchOptions(public val blocksPerTick: Int = 4096, public val physics: Boolean = false) {
    init {
        require(blocksPerTick > 0) { "A batch writes at least one block a tick, but was $blocksPerTick." }
    }
}

/**
 * How far a batch has come: [applied] of [total] writes, and [partsDone] of [parts] region parts finished.
 * [parts] is 0 while a large batch, whose edits touch more than 1,024 chunks together, is still being split off the tick threads.
 */
@SculkExperimental
public data class BatchProgress(public val applied: Long, public val total: Long, public val partsDone: Int, public val parts: Int) {
    /** From 0 to 1; 1 for an empty batch. */
    public val fraction: Double get() = if (total == 0L) 1.0 else applied.toDouble() / total
}

/**
 * A running [Worlds.edit]. Closing it cancels the batch: no part writes another block after the
 * tick it is in, and what was written stays. Idempotent and thread-safe.
 */
@SculkExperimental
public interface BlockBatch : SculkHandle {
    /**
     * Progress counts completed writes after each slice, including a partial slice when a part fails
     * or is cancelled. Read it from any thread or collect it.
     */
    public val progress: StateFlow<BatchProgress>

    /**
     * Suspends until the batch ends and returns its final progress: [SculkResult.Success] when
     * every write was made, [BatchCancelled] when it was closed or its scope closed first, and
     * [SculkFailure.OperationFailed] when a chunk could not be loaded, a write threw, or the server
     * stopped running a part, as when the world is unloaded; any of these stops every part.
     * Cancelling the caller does not cancel the batch.
     */
    public suspend fun await(): SculkResult<BatchProgress>
}

/** The batch was cancelled after [progress]; what it wrote before then stays in the world. */
@SculkExperimental
public class BatchCancelled(public val progress: BatchProgress) : SculkFailure() {
    override val message: String get() = "The block batch was cancelled after ${progress.applied} of ${progress.total} writes."

    override val hint: String get() = "Batches are not atomic; run it again, or undo what it wrote, if the world must not stay half-edited."
}
