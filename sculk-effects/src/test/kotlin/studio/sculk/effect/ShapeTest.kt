package studio.sculk.effect

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.effect.Fixtures.near
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

/** Shapes: how many points each makes for a density, where they lie, and the limits that keep a typo from flooding a server. */
class ShapeTest {
    @Test
    fun `a line runs from its start to its end with points no further apart than one over the density`() {
        val line = Shape.line(Vec3d.ZERO, Vec3d(2.0, 0.0, 0.0), density = 4.0)
        assertEquals(9, line.size)
        assertEquals(Vec3d.ZERO, line.points.first())
        assertEquals(Vec3d(2.0, 0.0, 0.0), line.points.last())
        line.points.zipWithNext().forEach { (a, b) -> assertTrue(b.minus(a).length <= 0.25 + 1e-12) }
    }

    @Test
    fun `a circle lies on its radius in the horizontal plane and repeats no point`() {
        val circle = Shape.circle(2.0, density = 4.0)
        assertEquals(ceil(2 * PI * 2.0 * 4.0).toInt(), circle.size)
        circle.points.forEach {
            assertTrue(near(2.0, it.length)) { "$it is off the circle" }
            assertEquals(0.0, it.y)
        }
        assertTrue(near(Vec3d(2.0, 0.0, 0.0), circle.points.first()))
        assertTrue(circle.points.drop(1).none { near(circle.points.first(), it, 1e-6) })
        // Counter-clockwise seen from above goes from +X towards +Z.
        assertTrue(circle.points[1].z > 0.0)
    }

    @Test
    fun `an arc includes both its ends`() {
        val arc = Shape.arc(1.0, 0.0, 90.0)
        assertTrue(near(Vec3d(1.0, 0.0, 0.0), arc.points.first()))
        assertTrue(near(Vec3d(0.0, 0.0, 1.0), arc.points.last()))
        assertThrows<IllegalArgumentException> { Shape.arc(1.0, 30.0, 30.0) }
    }

    @Test
    fun `a polygon passes through every corner once`() {
        val square = Shape.polygon(4, 1.0, density = 2.0)
        listOf(Vec3d(1.0, 0.0, 0.0), Vec3d(0.0, 0.0, 1.0), Vec3d(-1.0, 0.0, 0.0), Vec3d(0.0, 0.0, -1.0)).forEach { corner ->
            assertEquals(1, square.points.count { near(corner, it) }) { "corner $corner" }
        }
        assertThrows<IllegalArgumentException> { Shape.polygon(2, 1.0) }
    }

    @Test
    fun `a sphere spreads its points over its surface`() {
        val sphere = Shape.sphere(1.0, density = 2.0)
        assertEquals(ceil(4 * PI * 4).toInt(), sphere.size)
        sphere.points.forEach { assertTrue(near(1.0, it.length)) }
        assertTrue(sphere.points.any { it.y > 0.9 } && sphere.points.any { it.y < -0.9 })
    }

    @Test
    fun `a helix climbs from the origin to its height`() {
        val helix = Shape.helix(1.0, 3.0, 2.0)
        assertTrue(near(Vec3d(1.0, 0.0, 0.0), helix.points.first()))
        assertTrue(near(Vec3d(1.0, 3.0, 0.0), helix.points.last()))
        helix.points.forEach { assertTrue(near(1.0, sqrt(it.x * it.x + it.z * it.z))) }
        helix.points.zipWithNext().forEach { (a, b) -> assertTrue(b.y >= a.y) }
    }

    @Test
    fun `a cube is its eight corners and the points along its twelve edges`() {
        val cube = Shape.cube(1.0, density = 4.0)
        // Each edge of one block at four points per block has three points between its corners.
        assertEquals(8 + 12 * 3, cube.size)
        cube.points.forEach { p -> assertTrue(listOf(p.x, p.y, p.z).count { near(0.5, abs(it)) } >= 2) { "$p is not on an edge" } }
    }

    @Test
    fun `no shape may exceed the point limit, even where its size would overflow an integer`() {
        assertThrows<IllegalArgumentException> { Shape.sphere(100.0, density = 4.0) }
        assertThrows<IllegalArgumentException> { Shape.line(Vec3d.ZERO, Vec3d(1e12, 0.0, 0.0)) }
        assertThrows<IllegalArgumentException> { Shape.circle(1.0, density = Double.POSITIVE_INFINITY) }
        assertThrows<IllegalArgumentException> { Shape.of(emptyList()) }
        assertThrows<IllegalArgumentException> { Shape.circle(-1.0) }
    }

    @Test
    fun `transforming a shape moves every point and leaves the original unchanged`() {
        val dot = Shape.of(listOf(Vec3d(1.0, 0.0, 0.0)))
        val moved = dot.scaled(2.0).rotated(Rotation3d.y(90.0)).moved(Vec3d(0.0, 1.0, 0.0))
        assertTrue(near(Vec3d(0.0, 1.0, -2.0), moved.points.single()))
        assertEquals(Vec3d(1.0, 0.0, 0.0), dot.points.single())
        assertEquals(2, dot.plus(moved).size)
    }

    @Test
    fun `thinning keeps points spread evenly from the first`() {
        val items = (0 until 100).toList()
        assertEquals(listOf(0, 25, 50, 75), thin(items, 4))
        assertEquals(items, thin(items, 500))
        assertEquals(emptyList<Int>(), thin(items, 0))
    }
}
