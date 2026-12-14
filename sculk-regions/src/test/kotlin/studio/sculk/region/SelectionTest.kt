package studio.sculk.region

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.effect.Shape
import studio.sculk.region.testing.FakeSelections

class SelectionTest {
    private val selections = FakeSelections()
    private val daisy = player("Daisy")

    @Test
    fun `two corners clicked in either order select the cuboid between them`() {
        selections.click(daisy, OVERWORLD, 10, 70, -5, left = false)
        assertNull(selections.selection(daisy))
        selections.click(daisy, OVERWORLD, -2, 64, 3, left = true)
        assertEquals(Cuboid(OVERWORLD, -2, 64, -5, 10, 70, 3), selections.selection(daisy))
        selections.click(daisy, OVERWORLD, 0, 60, 0, left = true)
        assertEquals(Cuboid(OVERWORLD, 0, 60, -5, 10, 70, 0), selections.selection(daisy))
    }

    @Test
    fun `a polygon needs three corners and spans the heights clicked`() {
        selections.click(daisy, OVERWORLD, 0, 64, 0, left = true, mode = SelectionMode.POLYGON)
        selections.click(daisy, OVERWORLD, 10, 70, 0, left = false, mode = SelectionMode.POLYGON)
        assertNull(selections.selection(daisy))
        selections.click(daisy, OVERWORLD, 0, 60, 10, left = false, mode = SelectionMode.POLYGON)
        assertEquals(
            Polygon(OVERWORLD, listOf(ColumnPosition(0, 0), ColumnPosition(10, 0), ColumnPosition(0, 10)), 60, 70),
            selections.selection(daisy),
        )
    }

    @Test
    fun `a left click starts a polygon over`() {
        repeat(3) { selections.click(daisy, OVERWORLD, it * 5, 64, it * it, left = it == 0, mode = SelectionMode.POLYGON) }
        selections.click(daisy, OVERWORLD, 100, 64, 100, left = true, mode = SelectionMode.POLYGON)
        assertNull(selections.selection(daisy))
    }

    @Test
    fun `clicking in another world or with another mode starts over`() {
        selections.click(daisy, OVERWORLD, 0, 64, 0, left = true)
        selections.click(daisy, NETHER, 5, 64, 5, left = false)
        assertNull(selections.selection(daisy))
        selections.click(daisy, NETHER, 0, 64, 0, left = true)
        assertEquals(Cuboid(NETHER, 0, 64, 0, 5, 64, 5), selections.selection(daisy))
        selections.click(daisy, NETHER, 0, 64, 0, left = false, mode = SelectionMode.POLYGON)
        assertNull(selections.selection(daisy))
    }

    @Test
    fun `a shape selected in code is the selection until a click replaces it`() {
        val sphere = Sphere(OVERWORLD, 0, 64, 0, 4.0)
        selections.select(daisy, sphere)
        assertEquals(sphere, selections.selection(daisy))
        selections.click(daisy, OVERWORLD, 1, 1, 1, left = true)
        assertNull(selections.selection(daisy))
        selections.clear(daisy)
        assertNull(selections.selection(daisy))
    }

    @Test
    fun `wands handed out are recorded and stacks are not read`() {
        selections.giveWand(daisy, SelectionMode.POLYGON)
        assertEquals(listOf(daisy.uniqueId to SelectionMode.POLYGON), selections.given)
        assertThrows<UnsupportedOperationException> { selections.wandMode(null) }
    }

    @Test
    fun `an outline follows block edges from the bounds' corner and stays within one emitter's points`() {
        val block = outline(Cuboid(OVERWORLD, 5, 5, 5, 5, 5, 5))
        assertTrue(block.all { it.x in 0.0..1.0 && it.y in 0.0..1.0 && it.z in 0.0..1.0 })
        assertTrue(block.any { it.x == 1.0 && it.y == 1.0 && it.z == 1.0 })
        val huge = outline(Cuboid(OVERWORLD, -5_000, -64, -5_000, 5_000, 320, 5_000))
        assertTrue(huge.size <= Shape.MAX_POINTS, "${huge.size}")
        val polygon = outline(Polygon(OVERWORLD, listOf(ColumnPosition(0, 0), ColumnPosition(30, 0), ColumnPosition(0, 30)), 0, 10))
        assertTrue(polygon.size <= Shape.MAX_POINTS && polygon.all { it.x in 0.0..31.0 && it.z in 0.0..31.0 })
    }
}
