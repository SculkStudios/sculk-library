package studio.sculk.worldedit

import kotlinx.coroutines.test.runTest
import org.bukkit.Location
import org.bukkit.block.data.BlockData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.execution.WorldKey
import studio.sculk.failureOrNull
import studio.sculk.getOrThrow
import studio.sculk.region.Cuboid
import studio.sculk.worldedit.testing.FakeWorldEdit
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.util.UUID

class WorldEditTest {
    private val overworld = WorldKey("minecraft:overworld")

    // A schematic 3 wide (x), 2 high and 2 long (z), its origin at its minimum corner.
    private fun pasted(turns: Int) = PasteBounds.of(overworld, intArrayOf(0, 0, 0), intArrayOf(2, 1, 1), turns, 100, 64, 200)

    @Test
    fun `an unturned paste covers the schematic from the paste point`() {
        assertEquals(Cuboid(overworld, 100, 64, 200, 102, 65, 201), pasted(0))
    }

    @Test
    fun `a clockwise quarter turn sends the schematic's east side south`() {
        assertEquals(Cuboid(overworld, 99, 64, 200, 100, 65, 202), pasted(1))
    }

    @Test
    fun `a half turn and three quarter turns mirror and turn back`() {
        assertEquals(Cuboid(overworld, 98, 64, 199, 100, 65, 200), pasted(2))
        assertEquals(Cuboid(overworld, 100, 64, 198, 101, 65, 200), pasted(3))
    }

    @Test
    fun `an origin inside the schematic offsets the box`() {
        val box = PasteBounds.of(overworld, intArrayOf(-1, 0, -1), intArrayOf(1, 0, 1), 0, 0, 10, 0)
        assertEquals(Cuboid(overworld, -1, 10, -1, 1, 10, 1), box)
    }

    @Test
    fun `a cuboid with its corners swapped is a programming error`() {
        assertThrows(IllegalArgumentException::class.java) { Cuboid(overworld, 5, 0, 0, 4, 0, 0) }
        assertThrows(IllegalArgumentException::class.java) { PasteOptions(quarterTurns = 4) }
        assertEquals(27L, Cuboid(overworld, 0, 0, 0, 2, 2, 2).volume)
    }

    @Test
    fun `the fake refuses an edit that spans regions as WorldEdit on Folia does`() = runTest {
        val edit = FakeWorldEdit(regionWidth = 256)
        val inside = Cuboid(overworld, 0, 0, 0, 255, 10, 255)
        val across = Cuboid(overworld, 250, 0, 0, 260, 10, 10)
        assertEquals(inside.volume.toInt(), edit.fill(inside, AIR).getOrThrow().blocksChanged)
        assertInstanceOf(SculkFailure.UnsupportedCapability::class.java, edit.fill(across, AIR).failureOrNull())
        assertEquals(listOf("fill"), edit.edits.map { it.kind })
    }

    @Test
    fun `a copied schematic saves, loads and pastes turned`() = runTest {
        val edit = FakeWorldEdit()
        val path = Path.of("arena.schem")
        val copied = edit.copy(Cuboid(overworld, 0, 0, 0, 2, 1, 1)).getOrThrow()
        edit.save(copied, path).getOrThrow()
        val loaded = edit.load(path).getOrThrow()
        val result = edit.paste(loaded, Location(null, 100.0, 64.0, 200.0), PasteOptions(quarterTurns = 1)).getOrThrow()
        assertEquals(pasted(1), result.bounds)
        assertInstanceOf(SculkFailure.InvalidInput::class.java, edit.load(Path.of("missing.schem")).failureOrNull())
    }

    @Test
    fun `a selection is kept per player`() {
        val edit = FakeWorldEdit()
        val alex = UUID.randomUUID()
        val box = Cuboid(overworld, 0, 0, 0, 1, 1, 1)
        edit.select(alex, box)
        assertEquals(box, edit.selection(alex))
        assertEquals(null, edit.selection(UUID.randomUUID()))
    }

    private companion object {
        // Block data needs a server; the fake never reads it, so a stand-in that refuses every call will do.
        val AIR: BlockData = Proxy.newProxyInstance(BlockData::class.java.classLoader, arrayOf(BlockData::class.java)) { _, _, _ ->
            throw UnsupportedOperationException()
        } as BlockData
    }
}
