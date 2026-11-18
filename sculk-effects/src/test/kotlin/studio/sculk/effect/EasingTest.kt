package studio.sculk.effect

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.effect.Fixtures.near

/** The easing curves: where they start and end, and the shapes that set them apart. */
class EasingTest {
    private val builtIn = listOf(
        Easing.LINEAR, Easing.STEP,
        Easing.IN_QUAD, Easing.OUT_QUAD, Easing.IN_OUT_QUAD,
        Easing.IN_CUBIC, Easing.OUT_CUBIC, Easing.IN_OUT_CUBIC,
        Easing.IN_SINE, Easing.OUT_SINE, Easing.IN_OUT_SINE,
        Easing.IN_EXPO, Easing.OUT_EXPO, Easing.IN_OUT_EXPO,
        Easing.IN_BACK, Easing.OUT_BACK, Easing.IN_OUT_BACK,
        Easing.IN_BOUNCE, Easing.OUT_BOUNCE, Easing.OUT_ELASTIC,
        Easing.steps(4), Easing.cubicBezier(0.25, 0.1, 0.25, 1.0),
    )

    @Test
    fun `every built-in curve starts at the earlier value and ends at the later one`() {
        for (easing in builtIn) {
            assertTrue(near(0.0, easing.ease(0.0), 1e-6)) { "$easing starts at ${easing.ease(0.0)}" }
            assertTrue(near(1.0, easing.ease(1.0), 1e-6)) { "$easing ends at ${easing.ease(1.0)}" }
        }
    }

    @Test
    fun `the in-out curves pass the middle at half way`() {
        listOf(Easing.LINEAR, Easing.IN_OUT_QUAD, Easing.IN_OUT_CUBIC, Easing.IN_OUT_SINE, Easing.IN_OUT_EXPO, Easing.IN_OUT_BACK).forEach {
            assertTrue(near(0.5, it.ease(0.5), 1e-9)) { "$it at half way is ${it.ease(0.5)}" }
        }
    }

    @Test
    fun `in curves start slow and out curves start fast`() {
        assertTrue(Easing.IN_QUAD.ease(0.25) < 0.25)
        assertTrue(Easing.OUT_QUAD.ease(0.25) > 0.25)
        assertEquals(0.0625, Easing.IN_QUAD.ease(0.25))
    }

    @Test
    fun `back curves overshoot and step curves hold`() {
        assertTrue((0..100).map { Easing.OUT_BACK.ease(it / 100.0) }.any { it > 1.0 })
        assertTrue(Easing.IN_BACK.ease(0.2) < 0.0)
        assertEquals(0.0, Easing.STEP.ease(0.999))
        assertEquals(listOf(0.0, 0.25, 0.5, 0.75, 1.0), listOf(0.1, 0.3, 0.6, 0.9, 1.0).map(Easing.steps(4)::ease))
        assertThrows<IllegalArgumentException> { Easing.steps(0) }
    }

    @Test
    fun `a cubic Bezier matches the CSS curves it is named after`() {
        val linear = Easing.cubicBezier(0.0, 0.0, 1.0, 1.0)
        assertTrue(near(0.3, linear.ease(0.3), 1e-6))
        // CSS `ease` at half way, as browsers compute it.
        assertTrue(near(0.8024, Easing.cubicBezier(0.25, 0.1, 0.25, 1.0).ease(0.5), 1e-3))
        assertThrows<IllegalArgumentException> { Easing.cubicBezier(1.5, 0.0, 0.5, 1.0) }
    }
}
