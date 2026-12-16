package studio.sculk.world

import org.bukkit.block.data.BlockData
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import studio.sculk.world.testing.FakeWorlds
import java.lang.reflect.Proxy
import kotlin.coroutines.cancellation.CancellationException

class BatchRunTest {
    private val executor = FakeExecutor(FakeExecutor.ThreadModel.REGIONIZED)
    private val scope = SculkScope.root("batch", executor) { throw it }
    private val world = WorldKey("sculk:arena")
    private val worlds = FakeWorlds(scope).add(world)
    private val stone = Proxy.newProxyInstance(BlockData::class.java.classLoader, arrayOf(BlockData::class.java)) { _, method, _ ->
        throw UnsupportedOperationException(method.name)
    } as BlockData

    @AfterEach
    fun close() {
        scope.close()
        executor.shutdown()
    }

    @Test
    fun `a fill spanning more chunks than an int holds is refused before planning`() {
        val edits = BlockEdits.fill(BlockBox(0, 0, 0, 799_999, 0, 799_999), stone)
        assertTrue(worlds.edit(world, edits) is SculkFailure.InvalidInput)
        assertTrue(worlds.loadedChunks(world).isEmpty())
    }

    @Test
    fun `the planning limit includes repeated visits to the same chunks and accepts exactly the limit`() {
        val box = BlockBox(0, 0, 0, 8191, 0, 4095)
        val edits = BlockEdits.Builder().fill(box, stone).fill(box, stone)
        val batch = worlds.edit(world, edits.build()).getOrThrow()
        batch.close()
        assertTrue(executor.run { batch.await() } is BatchCancelled)
        assertTrue(worlds.edit(world, edits.set(0, 0, 0, stone).build()) is SculkFailure.InvalidInput)
        assertTrue(worlds.loadedChunks(world).isEmpty())
    }

    @Test
    fun `Paper orders chunks by section then row and checks cancellation during the sort`() {
        val chunks = listOf(ChunkPosition(16, 0), ChunkPosition(0, 2), ChunkPosition(-1, 2), ChunkPosition(1, 0))
        assertEquals(listOf(chunks[2], chunks[3], chunks[1], chunks[0]), BatchRun.partition(chunks, null).single())
        var checks = 0
        assertThrows<CancellationException> {
            BatchRun.partition(List(4096) { ChunkPosition(it, 0) }, null) {
                if (++checks == 3) throw CancellationException("closed")
            }
        }
    }

    @Test
    fun `planning checks for cancellation within a single long row of chunks`() {
        val edits = BlockEdits.fill(BlockBox(0, 0, 0, 16 * 8192 - 1, 0, 0), stone)
        var checks = 0
        assertThrows<CancellationException> {
            BatchRun.groupByChunk(edits) {
                if (++checks == 2) throw CancellationException("closed")
            }
        }
        assertEquals(2, checks)
    }
}
