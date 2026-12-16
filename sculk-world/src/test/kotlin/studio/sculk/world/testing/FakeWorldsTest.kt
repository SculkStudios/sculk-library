package studio.sculk.world.testing

import kotlinx.coroutines.runBlocking
import org.bukkit.block.data.BlockData
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.getOrThrow
import studio.sculk.testkit.FakeExecutor
import studio.sculk.world.BatchCancelled
import studio.sculk.world.BatchOptions
import studio.sculk.world.BlockBox
import studio.sculk.world.BlockEdits
import studio.sculk.world.ChunkArea
import studio.sculk.world.ChunkPosition
import studio.sculk.world.TicketLedger
import studio.sculk.world.WorldLoad
import studio.sculk.world.WorldSpec
import studio.sculk.world.WorldUnloadRefused
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CyclicBarrier

class FakeWorldsTest {
    private val overworld = WorldKey("minecraft:overworld")
    private val arena = WorldKey("sculk:arena")
    private val stone = block("stone")
    private val glass = block("glass")

    private val executor = FakeExecutor(FakeExecutor.ThreadModel.REGIONIZED)
    private val failures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
    private val sculk = SculkScope.root("test", executor) { failures += it }

    @AfterEach
    fun close() {
        assertEquals(emptyList<Throwable>(), failures.toList())
        sculk.close()
        executor.shutdown()
    }

    private fun worlds(shift: Int? = 4) = FakeWorlds(sculk, shift).add(overworld).add(arena, minY = 0, maxY = 128)

    @Test
    fun `a batch writes every block it was given, the later of two writes to one block winning`() {
        val worlds = worlds()
        val edits = BlockEdits.of {
            fill(BlockBox(0, 0, 0, 31, 1, 31), stone)
            set(5, 1, 5, glass)
        }
        val batch = worlds.edit(arena, edits).getOrThrow()
        val result = executor.run { batch.await() }.getOrThrow()
        assertEquals(edits.volume, result.applied)
        assertEquals(32 * 2 * 32, worlds.writtenBlocks(arena))
        assertSame(glass, worlds.blockAt(arena, 5, 1, 5))
        assertSame(stone, worlds.blockAt(arena, 31, 0, 31))
    }

    @Test
    fun `no part writes more than its budget in one tick, and progress shows each tick's writes`() {
        val worlds = worlds()
        val budget = 100
        val batch = worlds.edit(
            arena,
            BlockEdits.fill(BlockBox(0, 0, 0, 15, 9, 15), stone),
            BatchOptions(blocksPerTick = budget),
        ).getOrThrow()
        var previous = 0L
        var ticks = 0
        while (batch.progress.value.applied < 2_560) {
            assertTrue(++ticks < 1_000, "the batch stalled at ${batch.progress.value}")
            executor.tick()
            val applied = batch.progress.value.applied
            assertTrue(applied - previous <= budget, "wrote ${applied - previous} in one tick")
            previous = applied
        }
        assertEquals(1, batch.progress.value.parts)
        assertTrue(executor.currentTick >= 2_560 / budget, "ended after ${executor.currentTick} ticks")
    }

    @Test
    fun `chunks are split by region section on a regionized server and kept in one part on Paper`() {
        val area = BlockEdits.fill(BlockBox(0, 0, 0, 16 * 16 * 2 - 1, 0, 15), stone)
        val regionized = worlds(shift = 4).edit(arena, area).getOrThrow()
        val paper = FakeWorlds(sculk, null).add(arena, 0, 128).edit(arena, area).getOrThrow()
        assertEquals(2, regionized.progress.value.parts)
        assertEquals(1, paper.progress.value.parts)
        executor.run { regionized.await().getOrThrow() to paper.await().getOrThrow() }
    }

    @Test
    fun `every write runs in the region context owning its chunk, across sections`() {
        val worlds = worlds(shift = 1)
        val edits = BlockEdits.fill(BlockBox(-40, 5, -40, 40, 5, 40), stone)
        val result = executor.run { worlds.edit(arena, edits).getOrThrow().await() }
        assertTrue(result is SculkResult.Success, "the fake refuses a write off its owner: $result")
    }

    @Test
    fun `closing a batch stops it between ticks, leaves what it wrote and reports how far it came`() {
        val worlds = worlds()
        val batch = worlds.edit(
            arena,
            BlockEdits.fill(BlockBox(0, 0, 0, 15, 99, 15), stone),
            BatchOptions(blocksPerTick = 256),
        ).getOrThrow()
        executor.tick(5)
        batch.close()
        val result = executor.run { batch.await() }
        assertTrue(result is BatchCancelled, "gave $result")
        val written = (result as BatchCancelled).progress.applied
        assertTrue(written in 1 until 25_600, "wrote $written")
        assertEquals(written, worlds.writtenBlocks(arena).toLong())
        executor.tick(5)
        assertEquals(written, worlds.writtenBlocks(arena).toLong())
    }

    @Test
    fun `closing the scope that owns a batch cancels it`() {
        val worlds = worlds()
        val owner = ResourceScope.root("session")
        val batch = worlds.edit(
            arena,
            BlockEdits.fill(BlockBox(0, 0, 0, 15, 99, 15), stone),
            BatchOptions(blocksPerTick = 64),
            owner,
        ).getOrThrow()
        executor.tick(2)
        owner.close()
        assertTrue(executor.run { batch.await() } is BatchCancelled)
    }

    @Test
    fun `a batch holds each chunk while writing it and releases every hold when it ends`() {
        val worlds = worlds()
        executor.run { worlds.edit(arena, BlockEdits.fill(BlockBox(0, 0, 0, 47, 0, 47), stone)).getOrThrow().await() }
        assertTrue(worlds.heldChunks(arena).isEmpty())
        assertEquals(9, worlds.ticketsAdded)
        assertEquals(worlds.ticketsAdded, worlds.ticketsRemoved)
    }

    @Test
    fun `edits outside the world's height are refused before anything is written`() {
        val worlds = worlds()
        val result = worlds.edit(arena, BlockEdits.fill(BlockBox(0, 100, 0, 0, 128, 0), stone))
        assertTrue(result is SculkFailure.InvalidInput, "gave $result")
        assertEquals(0, worlds.writtenBlocks(arena))
        assertTrue(worlds.edit(WorldKey("sculk:nowhere"), BlockEdits.fill(BlockBox.of(0, 0, 0), stone)) is SculkFailure.InvalidInput)
    }

    @Test
    fun `an empty batch completes at once with nothing to do`() {
        val batch = worlds().edit(arena, BlockEdits.of {}).getOrThrow()
        val result = executor.run { batch.await() }.getOrThrow()
        assertEquals(0, result.parts)
        assertEquals(1.0, result.fraction)
    }

    @Test
    fun `overlapping tickets share one platform ticket per chunk, removed with the last hold`() {
        val worlds = worlds()
        val center = ChunkPosition(0, 0)
        val (first, second) = executor.run {
            worlds.ticket(overworld, ChunkArea.around(center, 1)).getOrThrow() to
                worlds.ticket(overworld, ChunkArea.of(center)).getOrThrow()
        }
        assertEquals(2, worlds.heldChunks(overworld)[center])
        assertEquals(9, worlds.ticketsAdded)
        first.close()
        assertEquals(mapOf(center to 1), worlds.heldChunks(overworld))
        assertFalse(first.isHeld)
        assertTrue(second.isHeld)
        second.close()
        second.close()
        assertTrue(worlds.heldChunks(overworld).isEmpty())
        assertEquals(9, worlds.ticketsRemoved)
    }

    @Test
    fun `a ticket is released when its scope closes`() {
        val worlds = worlds()
        val scope = ResourceScope.root("arena-session")
        val ticket = executor.run { worlds.ticket(arena, ChunkArea(0, 0, 3, 3), scope).getOrThrow() }
        assertEquals(16, worlds.heldChunks(arena).size)
        scope.close()
        assertFalse(ticket.isHeld)
        assertTrue(worlds.heldChunks(arena).isEmpty())
    }

    // A lookup can be overtaken after reading the registry, before its caller acts on the result.
    private fun intercept(worlds: FakeWorlds, onRead: (WorldLoad) -> Unit): WorldLoad {
        val field = FakeWorlds::class.java.getDeclaredField("worlds").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val original = field.get(worlds) as Map<WorldKey, WorldLoad>
        val gated = object : ConcurrentHashMap<WorldKey, WorldLoad>(original) {
            override fun get(key: WorldKey): WorldLoad? = super.get(key)?.also { if (key == arena) onRead(it) }
        }
        field.set(worlds, gated)
        return original.getValue(arena)
    }

    @Test
    fun `a second unload and a replacement can overtake an unload without losing the replacement`() {
        val worlds = worlds()
        var paused = false
        val area = ChunkArea(0, 0, 0, 0)
        intercept(worlds) {
            if (!paused) {
                paused = true
                runBlocking {
                    worlds.unload(arena).getOrThrow()
                    worlds.create(WorldSpec(arena)).getOrThrow()
                    worlds.ticket(arena, area).getOrThrow()
                }
            }
        }
        runBlocking { worlds.unload(arena).getOrThrow() }
        assertTrue(paused)
        assertEquals(listOf(overworld, arena), worlds.loaded())
        assertEquals(mapOf(ChunkPosition(0, 0) to 1), worlds.heldChunks(arena))
        runBlocking { worlds.unload(arena).getOrThrow() }
        assertEquals(worlds.ticketsAdded, worlds.ticketsRemoved)
    }

    @Test
    fun `unloading after the first chunk rolls back every partial hold before the ticket returns`() {
        val worlds = worlds()
        val owner = sculk.resources
        val baseline = owner.snapshot().resources
        val ledger = FakeWorlds::class.java.getDeclaredField("ledger").apply { isAccessible = true }.get(worlds) as TicketLedger
        var unloaded = false
        val old = intercept(worlds) { load ->
            if (!unloaded && ledger.holds(load).size == 1) {
                unloaded = true
                runBlocking { worlds.unload(arena).getOrThrow() }
            }
        }
        val result = runBlocking { worlds.ticket(arena, ChunkArea(0, 0, 1, 0), owner) }
        assertTrue(unloaded)
        assertTrue(result is SculkFailure.OperationFailed, "gave $result")
        assertEquals(1, worlds.ticketsAdded)
        assertEquals(1, worlds.ticketsRemoved)
        assertTrue(ledger.holds(old).isEmpty())
        assertEquals(baseline, owner.snapshot().resources)
    }

    @Test
    fun `a world unloaded while chunks are being held fails the ticket and leaves no hold behind`() {
        repeat(50) {
            val worlds = worlds()
            val start = CyclicBarrier(2)
            val unloading = CompletableFuture.runAsync {
                start.await()
                runBlocking { worlds.unload(arena, save = false).getOrThrow() }
            }
            start.await()
            val result = runBlocking { worlds.ticket(arena, ChunkArea(0, 0, 31, 31)) }
            unloading.join()
            if (result is SculkFailure) {
                assertTrue(
                    result is SculkFailure.OperationFailed || result is SculkFailure.InvalidInput,
                    "gave $result",
                )
            }
            assertEquals(worlds.ticketsAdded, worlds.ticketsRemoved)
        }
    }

    @Test
    fun `a closed ticket is no longer owned by the scope it was taken in`() {
        val worlds = worlds()
        val scope = ResourceScope.root("arena-session")
        repeat(3) { executor.run { worlds.ticket(arena, ChunkArea(0, 0, 1, 1), scope).getOrThrow() }.close() }
        assertEquals(0, scope.snapshot().resources)
        assertTrue(worlds.heldChunks(arena).isEmpty())
    }

    @Test
    fun `a ticket refuses more chunks than the limit, a world that is not loaded and a closed scope`() {
        val worlds = worlds()
        val closed = ResourceScope.root("closed").also { it.close() }
        executor.run {
            assertTrue(worlds.ticket(arena, ChunkArea(0, 0, 32, 32)) is SculkFailure.InvalidInput)
            assertTrue(worlds.ticket(WorldKey("sculk:nowhere"), ChunkArea.of(ChunkPosition(0, 0))) is SculkFailure.InvalidInput)
            assertThrows<IllegalStateException> { worlds.ticket(arena, ChunkArea.of(ChunkPosition(0, 0)), closed) }
        }
        assertTrue(worlds.heldChunks(arena).isEmpty())
    }

    @Test
    fun `a ticket accepts exactly the limit and refuses an area whose size no int holds`() {
        val worlds = worlds()
        executor.run {
            assertEquals(1024, worlds.ticket(arena, ChunkArea(0, 0, 31, 31)).getOrThrow().area.size)
            val everything = ChunkArea(Int.MIN_VALUE, Int.MIN_VALUE, Int.MAX_VALUE, Int.MAX_VALUE)
            assertTrue(worlds.ticket(arena, everything) is SculkFailure.InvalidInput)
            assertTrue(worlds.ticket(arena, ChunkArea(Int.MIN_VALUE, 0, Int.MAX_VALUE, 0)) is SculkFailure.InvalidInput)
        }
        assertEquals(1024, worlds.heldChunks(arena).size)
    }

    @Test
    fun `a ticket from before a world was unloaded holds and releases nothing in the one loaded next`() {
        val worlds = worlds()
        val area = ChunkArea(0, 0, 1, 1)
        executor.run {
            val old = worlds.ticket(arena, area).getOrThrow()
            worlds.unload(arena).getOrThrow()
            assertEquals(worlds.ticketsAdded, worlds.ticketsRemoved)
            worlds.create(WorldSpec(arena)).getOrThrow()
            assertTrue(worlds.heldChunks(arena).isEmpty())
            val new = worlds.ticket(arena, area).getOrThrow()
            assertEquals(8, worlds.ticketsAdded)
            old.close()
            assertEquals(4, worlds.heldChunks(arena).size)
            new.close()
        }
        assertEquals(8, worlds.ticketsRemoved)
    }

    @Test
    fun `a batch fails when its world is unloaded and writes nothing in the one loaded next`() {
        val worlds = worlds()
        val batch = worlds.edit(
            arena,
            BlockEdits.fill(BlockBox(0, 0, 0, 15, 99, 15), stone),
            BatchOptions(blocksPerTick = 64),
        ).getOrThrow()
        executor.tick(5)
        assertTrue(batch.progress.value.applied > 0)
        val result = executor.run {
            worlds.unload(arena).getOrThrow()
            worlds.create(WorldSpec(arena)).getOrThrow()
            batch.await()
        }
        assertTrue(result is SculkFailure.OperationFailed, "gave $result")
        assertEquals(0, worlds.writtenBlocks(arena))
        assertTrue(worlds.heldChunks(arena).isEmpty())
    }

    @Test
    fun `a batch one of whose regions the server refuses fails instead of reporting success`() {
        val refusing = object : SculkExecutor by executor {
            override fun schedule(context: ExecutionContext, delayTicks: Int, work: SculkExecutor.Work): SculkHandle {
                check((context as? ExecutionContext.Region)?.chunkX != 16) { "The region's world is not loaded." }
                return executor.schedule(context, delayTicks, work)
            }
        }
        val scope = SculkScope.root("refusing", refusing) { failures += it }
        val worlds = FakeWorlds(scope, 4).add(overworld).add(arena, minY = 0, maxY = 128)
        val batch = worlds.edit(arena, BlockEdits.fill(BlockBox(0, 0, 0, 16 * 17 - 1, 0, 15), stone)).getOrThrow()
        val result = executor.run { batch.await() }
        assertTrue(result is SculkFailure.OperationFailed, "gave $result")
        assertTrue(worlds.heldChunks(arena).isEmpty())
        scope.close()
    }

    @Test
    fun `a large batch is split after it started, not by the caller, and writes everything`() {
        val worlds = worlds()
        val chunks = 1_025
        val batch = worlds.edit(arena, BlockEdits.fill(BlockBox(0, 0, 0, 16 * chunks - 1, 0, 0), stone)).getOrThrow()
        assertEquals(0, batch.progress.value.parts)
        val result = executor.run(maxTicks = 10_000) { batch.await() }.getOrThrow()
        assertEquals(chunks * 16L, result.applied)
        assertEquals(65, result.parts)
        assertEquals(65, result.partsDone)
    }

    @Test
    fun `closing a large batch before it was split cancels it`() {
        val worlds = worlds()
        val batch = worlds.edit(arena, BlockEdits.fill(BlockBox(0, 0, 0, 16 * 2_000 - 1, 0, 0), stone)).getOrThrow()
        batch.close()
        assertTrue(executor.run { batch.await() } is BatchCancelled)
        assertEquals(0, worlds.writtenBlocks(arena))
    }

    @Test
    fun `creating loads the world once, and a refusing server fails as Folia does`() {
        val worlds = worlds()
        val spec = WorldSpec(WorldKey("sculk:lobby"))
        executor.run {
            assertEquals(spec.key, worlds.create(spec).getOrThrow())
            assertEquals(spec.key, worlds.create(spec).getOrThrow())
            worlds.refuseCreation = "Folia refuses it"
            assertTrue(worlds.create(WorldSpec(WorldKey("sculk:other"))) is SculkFailure.UnsupportedCapability)
        }
        assertEquals(listOf(spec), worlds.created)
        assertEquals(listOf(overworld, arena, spec.key), worlds.loaded())
    }

    @Test
    fun `unloading refuses the primary world, a world with players and a cancelled unload, and unloads otherwise`() {
        val worlds = worlds()
        executor.run {
            assertEquals(WorldUnloadRefused.Reason.PRIMARY_WORLD, (worlds.unload(overworld) as WorldUnloadRefused).reason)
            worlds.setPlayers(arena, 1)
            assertEquals(WorldUnloadRefused.Reason.PLAYERS_PRESENT, (worlds.unload(arena) as WorldUnloadRefused).reason)
            worlds.setPlayers(arena, 0)
            worlds.cancelUnloads = true
            assertEquals(WorldUnloadRefused.Reason.CANCELLED, (worlds.unload(arena) as WorldUnloadRefused).reason)
            worlds.cancelUnloads = false
            worlds.unload(arena).getOrThrow()
            assertTrue(worlds.unload(arena) is SculkFailure.InvalidInput)
        }
        assertEquals(listOf(overworld), worlds.loaded())
        assertNull(worlds.loaded().firstOrNull { it == arena })
    }

    private fun block(name: String): BlockData = Proxy.newProxyInstance(BlockData::class.java.classLoader, arrayOf(BlockData::class.java)) {
            self,
            method,
            args,
        ->
        when (method.name) {
            "toString" -> name
            "hashCode" -> System.identityHashCode(self)
            "equals" -> self === args?.get(0)
            else -> throw UnsupportedOperationException(method.name)
        }
    } as BlockData
}
