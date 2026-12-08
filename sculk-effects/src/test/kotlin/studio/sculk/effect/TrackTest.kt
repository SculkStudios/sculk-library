package studio.sculk.effect

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.effect.Fixtures.near

/** Tracks: blending between keyframes, easing on arrival, and what happens before, after and around the loop. */
class TrackTest {
    private val ramp = track(Interpolator.DOUBLE) {
        at(0, 0.0)
        at(10, 10.0)
        at(20, 0.0, Easing.IN_QUAD)
    }

    @Test
    fun `a track blends linearly between keyframes and holds them exactly`() {
        assertEquals(0.0, ramp.sample(0L))
        assertEquals(5.0, ramp.sample(5L))
        assertEquals(10.0, ramp.sample(10L))
        assertEquals(2.5, ramp.sample(2.5))
        assertEquals(20, ramp.durationTicks)
    }

    @Test
    fun `a keyframe's easing shapes the way into it, not out of it`() {
        // Halfway from 10 down to 0 with IN_QUAD has covered a quarter of the way.
        assertEquals(7.5, ramp.sample(15L))
    }

    @Test
    fun `a track played once holds its first value before it and its last after it`() {
        assertEquals(0.0, ramp.sample(-5L))
        assertEquals(0.0, ramp.sample(500L))
        val late = Track.of(Interpolator.DOUBLE, listOf(Keyframe(10, 1.0), Keyframe(20, 2.0)))
        assertEquals(1.0, late.sample(3L))
    }

    @Test
    fun `a repeating track starts again every duration, before its start too`() {
        val saw = track(Interpolator.DOUBLE) {
            loop = Loop.REPEAT
            at(0, 0.0)
            at(10, 1.0)
        }
        assertEquals(0.3, saw.sample(3L), 1e-12)
        assertEquals(0.3, saw.sample(13L), 1e-12)
        assertEquals(0.0, saw.sample(20L))
        assertEquals(0.7, saw.sample(-3L), 1e-12)
    }

    @Test
    fun `a ping-pong track plays back down the same curve it went up`() {
        val bounce = track(Interpolator.DOUBLE) {
            loop = Loop.PING_PONG
            at(0, 0.0)
            at(10, 1.0, Easing.OUT_QUAD)
        }
        assertEquals(1.0, bounce.sample(10L))
        for (offset in 0..10) assertEquals(bounce.sample(10L - offset), bounce.sample(10L + offset), 1e-12)
        assertEquals(bounce.sample(3L), bounce.sample(23L), 1e-12)
    }

    @Test
    fun `keyframes must be in increasing tick order and there must be one`() {
        assertThrows<IllegalArgumentException> { Track.of(Interpolator.DOUBLE, listOf(Keyframe(5, 0.0), Keyframe(5, 1.0))) }
        assertThrows<IllegalArgumentException> { Track.of(Interpolator.DOUBLE, emptyList()) }
        assertThrows<IllegalArgumentException> { Keyframe(-1, 0.0) }
        assertThrows<IllegalArgumentException> { ramp.sample(Double.NaN) }
    }

    @Test
    fun `a constant track is the same value at every tick and equals another of that value`() {
        val still = Track.constant(Vec3d(1.0, 2.0, 3.0))
        assertTrue(still.isConstant)
        assertEquals(Vec3d(1.0, 2.0, 3.0), still.sample(-100L))
        assertEquals(Vec3d(1.0, 2.0, 3.0), still.sample(100L))
        assertEquals(still, Track.constant(Vec3d(1.0, 2.0, 3.0)))
    }

    @Test
    fun `vectors blend along the line between them and overshoot past the end when the easing does`() {
        val move = Track.of(Interpolator.VEC3, listOf(Keyframe(0, Vec3d.ZERO), Keyframe(10, Vec3d(10.0, 0.0, 0.0), Easing.OUT_BACK)))
        assertTrue((0..10).map { move.sample(it.toLong()).x }.any { it > 10.0 })
        assertEquals(Vec3d(10.0, 0.0, 0.0), move.sample(10L))
    }

    @Test
    fun `a spin turns one full revolution per period at an even pace`() {
        val spin = Track.spin(periodTicks = 120)
        val point = Vec3d(1.0, 0.0, 0.0)
        assertTrue(near(Rotation3d.y(90.0).apply(point), spin.sample(30L).apply(point), 1e-9))
        assertTrue(near(Rotation3d.y(270.0).apply(point), spin.sample(90L).apply(point), 1e-9))
        assertTrue(near(point, spin.sample(120L).apply(point), 1e-9))
        assertTrue(near(spin.sample(10L).apply(point), spin.sample(130L).apply(point), 1e-9))
        assertThrows<IllegalArgumentException> { Track.spin(2) }
    }

    @Test
    fun `colours blend channel by channel and stay within a byte`() {
        assertEquals(0xFF800080.toInt(), Interpolator.ARGB.interpolate(0xFFFF0000.toInt(), 0xFF0000FF.toInt(), 0.5))
        assertEquals(0xFFFF0000.toInt(), Interpolator.ARGB.interpolate(0xFFFF0000.toInt(), 0xFF0000FF.toInt(), -0.5))
    }

    @Test
    fun `a held value changes only when the later keyframe is reached`() {
        val labels = Track.of(Interpolator.hold(), listOf(Keyframe(0, "ready"), Keyframe(10, "go")))
        assertEquals("ready", labels.sample(9L))
        assertEquals("go", labels.sample(10L))
    }
}
