package studio.sculk.world

import org.bukkit.block.data.BlockData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.ResourceScope
import studio.sculk.SculkHandle
import studio.sculk.execution.SectionPosition
import studio.sculk.execution.WorldKey
import java.lang.reflect.Proxy

class WorldValuesTest {
    private val scope = ResourceScope.root("tickets")

    private class RecordedLoad : WorldLoad {
        override val key = WorldKey("minecraft:overworld")
        override var isLoaded = true
        val added = mutableListOf<ChunkPosition>()
        val removed = mutableListOf<ChunkPosition>()

        var onTicket: () -> Unit = {}

        override fun ticket(chunk: ChunkPosition): SculkHandle {
            onTicket()
            added += chunk
            return SculkHandle { removed += chunk }
        }
    }

    @Test
    fun `a ray along x covers every chunk it crosses and those within half a block of its line`() {
        val chunks = RayChunks.along(1.0, 8.0, 1.0, 0.0, 40.0).toSet()
        assertEquals((0..2).map { ChunkPosition(it, 0) }.toSet(), chunks)
        val nearEdge = RayChunks.along(1.0, 15.8, 1.0, 0.0, 20.0).toSet()
        assertTrue(ChunkPosition(1, 1) in nearEdge && ChunkPosition(1, 0) in nearEdge, "near the z edge: $nearEdge")
    }

    @Test
    fun `a diagonal ray covers the chunks at the corners it clips`() {
        val step = Math.sqrt(0.5)
        val chunks = RayChunks.along(15.9, 0.1, step, step, 30.0).toSet()
        assertTrue(ChunkPosition(0, 0) in chunks && ChunkPosition(1, 1) in chunks, "$chunks")
        assertTrue(ChunkPosition(1, 0) in chunks || ChunkPosition(0, 1) in chunks, "a corner crossing keeps its neighbours: $chunks")
    }

    @Test
    fun `the default worlds' folder names resolve to their keys whatever the level is called`() {
        assertEquals(WorldKeys.OVERWORLD, WorldKeys.defaultFolder("world", "world"))
        assertEquals(WorldKeys.THE_NETHER, WorldKeys.defaultFolder("world", "world_nether"))
        assertEquals(WorldKeys.THE_END, WorldKeys.defaultFolder("survival", "survival_the_end"))
        assertNull(WorldKeys.defaultFolder("world", "world_nether_backup"))
    }

    @Test
    fun `a paper batch is one part ordered by sixteen-chunk squares, a regionized one a part per section`() {
        val chunks = listOf(ChunkPosition(40, 0), ChunkPosition(0, 0), ChunkPosition(1, 0), ChunkPosition(17, 0))
        val paper = BatchRun.partition(chunks, null)
        assertEquals(listOf(listOf(ChunkPosition(0, 0), ChunkPosition(1, 0), ChunkPosition(17, 0), ChunkPosition(40, 0))), paper)
        val folia = BatchRun.partition(chunks, SectionPosition.DEFAULT_SHIFT)
        assertEquals(
            listOf(listOf(ChunkPosition(0, 0), ChunkPosition(1, 0)), listOf(ChunkPosition(17, 0)), listOf(ChunkPosition(40, 0))),
            folia,
        )
    }

    @Test
    fun `holds on one chunk share one ticket, which closes once with the last of them`() {
        val world = RecordedLoad()
        val chunk = ChunkPosition(3, 4)
        val ledger = TicketLedger()
        repeat(2) { ledger.acquire(world, chunk) }
        assertEquals(listOf(chunk), world.added)
        ledger.release(world, chunk)
        assertTrue(world.removed.isEmpty())
        repeat(2) { ledger.release(world, chunk) }
        assertEquals(listOf(chunk), world.removed)
        assertTrue(ledger.holds(world).isEmpty())
    }

    @Test
    fun `a closed ticket releases what it acquired once, and acquires nothing more`() {
        val world = RecordedLoad()
        val ticket = LedgerTicket(world, ChunkArea(0, 0, 1, 0), TicketLedger(), scope)
        ticket.acquire(ChunkPosition(0, 0))
        ticket.acquire(ChunkPosition(0, 0))
        ticket.close()
        ticket.acquire(ChunkPosition(1, 0))
        ticket.close()
        assertEquals(1, world.added.size)
        assertEquals(1, world.removed.size)
    }

    @Test
    fun `a ticket closed while it takes a chunk gives that chunk up`() {
        val world = RecordedLoad()
        val chunk = ChunkPosition(0, 0)
        val ledger = TicketLedger()
        val ticket = LedgerTicket(world, ChunkArea.of(chunk), ledger, scope)
        world.onTicket = ticket::close
        ticket.acquire(chunk)
        assertEquals(listOf(chunk), world.removed)
        assertTrue(ledger.holds(world).isEmpty())
    }

    @Test
    fun `a chunk held in a world is ticketed anew in the next world loaded under its key`() {
        val ledger = TicketLedger()
        val chunk = ChunkPosition(3, 4)
        val earlier = RecordedLoad()
        val area = ChunkArea.of(chunk)
        val old = LedgerTicket(earlier, area, ledger, scope).also { it.acquire(chunk) }
        earlier.isLoaded = false
        val later = RecordedLoad()
        val new = LedgerTicket(later, area, ledger, scope).also { it.acquire(chunk) }
        assertEquals(listOf(chunk), later.added)
        old.close()
        assertTrue(later.removed.isEmpty())
        assertEquals(mapOf(chunk to 1), ledger.holds(later))
        new.close()
        assertEquals(listOf(chunk), later.removed)
    }

    @Test
    fun `no chunk is held in a world that was unloaded`() {
        val ledger = TicketLedger()
        val world = RecordedLoad().apply { isLoaded = false }
        assertThrows<IllegalStateException> { ledger.acquire(world, ChunkPosition(0, 0)) }
        assertTrue(world.added.isEmpty())
        assertTrue(ledger.holds(world).isEmpty())
    }

    @Test
    fun `areas and boxes refuse inverted corners and measure what they hold`() {
        assertThrows<IllegalArgumentException> { ChunkArea(1, 0, 0, 0) }
        assertThrows<IllegalArgumentException> { BlockBox(0, 1, 0, 0, 0, 0) }
        assertEquals(25L, ChunkArea.around(ChunkPosition(0, 0), 2).size)
        assertEquals(ChunkArea(-1, -1, 0, 0), ChunkArea.under(BlockBox.between(-1, 0, -16, 15, 5, 15)))
        assertEquals(27L, BlockBox.between(2, 2, 2, 0, 0, 0).volume)
        assertEquals(ChunkPosition(-1, 2), ChunkPosition.ofBlock(-1, 32))
    }

    @Test
    fun `areas, boxes and edits too large to count measure the largest number instead of wrapping`() {
        val all = Int.MIN_VALUE..Int.MAX_VALUE
        assertEquals(1L shl 32, ChunkArea(all.first, 0, all.last, 0).size)
        assertEquals(Long.MAX_VALUE, ChunkArea(all.first, all.first, all.last, all.last).size)
        val box = BlockBox(all.first, all.first, all.first, all.last, all.last, all.last)
        assertEquals(Long.MAX_VALUE, box.volume)
        assertEquals(Long.MAX_VALUE, BlockEdits.of { repeat(2) { fill(box, blockData()) } }.volume)
    }

    private fun blockData(): BlockData = Proxy.newProxyInstance(
        BlockData::class.java.classLoader,
        arrayOf(BlockData::class.java),
    ) { _, method, _ -> throw UnsupportedOperationException(method.name) } as BlockData

    @Test
    fun `border specs refuse sizes, centres and damage Minecraft does not allow`() {
        assertThrows<IllegalArgumentException> { BorderSpec(0.0, 0.0, 0.5) }
        assertThrows<IllegalArgumentException> { BorderSpec(0.0, 0.0, BorderSpec.MAX_SIZE * 2) }
        assertThrows<IllegalArgumentException> { BorderSpec(3.0e7, 0.0, 100.0) }
        assertThrows<IllegalArgumentException> { BorderSpec(0.0, 0.0, 100.0, damagePerBlock = -1.0) }
        assertThrows<IllegalArgumentException> { BorderSpec(0.0, Double.NaN, 100.0) }
        BorderSpec(-2.9e7, 2.9e7, BorderSpec.MAX_SIZE)
    }

    @Test
    fun `batch options refuse a budget of nothing`() {
        assertThrows<IllegalArgumentException> { BatchOptions(blocksPerTick = 0) }
        assertThrows<IllegalArgumentException> { RayOptions(raySize = -1.0) }
    }
}
