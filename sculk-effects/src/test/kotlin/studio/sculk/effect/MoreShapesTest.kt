package studio.sculk.effect

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.awt.image.BufferedImage
import kotlin.math.abs

class MoreShapesTest {
    private fun spacing(shape: Shape): List<Double> = shape.points.zipWithNext { a, b -> b.minus(a).length }

    @Test
    fun `a heart is as wide as asked, upright and evenly spaced`() {
        val heart = Shape.heart(4.0, density = 8.0)
        val xs = heart.points.map { it.x }
        assertEquals(4.0, xs.max() - xs.min(), 0.05)
        assertTrue(heart.points.all { it.z == 0.0 })
        val gaps = spacing(heart)
        // Only a step across the sharp notch or tip is a shorter chord than the arc it spans.
        assertTrue(gaps.count { abs(it - 1.0 / 8) > 0.01 } <= 2, "gaps ${gaps.min()} to ${gaps.max()}")
    }

    @Test
    fun `a spiral winds out from the origin to its radius`() {
        val spiral = Shape.spiral(3.0, turns = 2.0)
        assertEquals(0.0, spiral.points.first().length, 1e-9)
        assertEquals(3.0, spiral.points.last().length, 1e-6)
        assertTrue(spiral.points.all { it.y == 0.0 })
    }

    @Test
    fun `a bitmap puts a point on every set pixel, centred, top row highest`() {
        val plus = Shape.bitmap(listOf(".#.", "###", ".#."), pixel = 1.0)
        assertEquals(5, plus.size)
        assertEquals(Vec3d(0.0, 1.0, 0.0), plus.points.first())
        assertEquals(Vec3d(-1.0, 0.0, 0.0), plus.points[1])
    }

    @Test
    fun `an image keeps its opaque pixels`() {
        val image = BufferedImage(4, 2, BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, 0xFFFF0000.toInt())
        image.setRGB(3, 1, 0x80FFFFFF.toInt())
        image.setRGB(2, 1, 0x10FFFFFF)
        assertEquals(2, Shape.image(image).size)
    }

    @Test
    fun `text is drawn as dots about as tall as asked`() {
        val text = Shape.text("Hi", height = 2.0, density = 8.0)
        val ys = text.points.map { it.y }
        assertTrue(text.size > 20, "only ${text.size} points")
        assertTrue(ys.max() - ys.min() in 1.0..2.5, "height ${ys.max() - ys.min()}")
        assertThrows<IllegalArgumentException> { Shape.text(" ", 1.0) }
    }
}
