package studio.sculk.effect

import org.bukkit.Color
import org.bukkit.Particle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.effect.Fixtures.near

/** Emitter specs: the frame each tick draws, and the limits an emitter keeps. */
class EmitterSpecTest {
    private val flame = ParticleSpec.of(Particle.FLAME)
    private val line = Shape.line(Vec3d.ZERO, Vec3d(1.0, 0.0, 0.0), density = 4.0)

    @Test
    fun `by default an emitter draws its whole shape every tick, forever, within normal range`() {
        val spec = emitter(line, flame)
        assertEquals(1, spec.periodTicks)
        assertEquals(null, spec.durationTicks)
        assertEquals(EmitterSpec.NORMAL_RANGE, spec.range)
        assertFalse(spec.isForced)
        assertTrue(spec.isStill)
        assertSame(line.points, spec.pointsAt(123L))
    }

    @Test
    fun `each frame is the shape scaled, turned and moved as its tracks are at that tick`() {
        val spec = emitter(Shape.of(listOf(Vec3d(1.0, 0.0, 0.0))), flame) {
            offset = track(Interpolator.VEC3) {
                at(0, Vec3d.ZERO)
                at(20, Vec3d(0.0, 10.0, 0.0))
            }
            rotation = Track.constant(Rotation3d.y(90.0))
            scale = Track.constant(2.0)
        }
        assertFalse(spec.isStill)
        assertTrue(near(Vec3d(0.0, 0.0, -2.0), spec.pointsAt(0L).single()))
        assertTrue(near(Vec3d(0.0, 5.0, -2.0), spec.pointsAt(10L).single()))
        assertTrue(near(Vec3d(0.0, 10.0, -2.0), spec.pointsAt(40L).single()))
    }

    @Test
    fun `a pen draws a few points a frame, walking the shape in order and wrapping round`() {
        val spec = emitter(line, flame) {
            periodTicks = 2
            pointsPerFrame = 2
        }
        assertEquals(5, line.size)
        assertEquals(line.points.subList(0, 2), spec.pointsAt(0L))
        assertEquals(line.points.subList(2, 4), spec.pointsAt(2L))
        // Tick 5 is in the third frame, which starts at the last point and wraps to the first.
        assertEquals(listOf(line.points[4], line.points[0]), spec.pointsAt(5L))
        assertEquals(listOf(line.points[3], line.points[4], line.points[0]), emitter(line, flame) { pointsPerFrame = 3 }.pointsAt(1L))
        assertEquals(line.size, emitter(line, flame) { pointsPerFrame = 50 }.pointsAt(7L).size)
    }

    @Test
    fun `a colour track recolours each frame and needs a particle with a colour`() {
        val spec = emitter(line, ParticleSpec.dust(Color.RED)) {
            color = track(Interpolator.ARGB) {
                at(0, 0xFFFF0000.toInt())
                at(10, 0xFF0000FF.toInt())
            }
        }
        assertEquals(ParticleData.Dust(Color.BLUE), spec.particleAt(10L).data)
        assertEquals(ParticleData.Dust(Color.fromARGB(0xFF800080.toInt())), spec.particleAt(5L).data)
        assertThrows<IllegalArgumentException> { emitter(line, flame) { color = Track.constant(0) } }
    }

    @Test
    fun `period, duration, range and pen size are checked`() {
        assertThrows<IllegalArgumentException> { emitter(line, flame) { periodTicks = 0 } }
        assertThrows<IllegalArgumentException> { emitter(line, flame) { durationTicks = 0 } }
        assertThrows<IllegalArgumentException> { emitter(line, flame) { range = EmitterSpec.MAX_RANGE + 1 } }
        assertThrows<IllegalArgumentException> { emitter(line, flame) { range = 0.0 } }
        assertThrows<IllegalArgumentException> { emitter(line, flame) { pointsPerFrame = 0 } }
        assertTrue(emitter(line, flame) { range = 64.0 }.isForced)
    }

    @Test
    fun `a copy changes only what it is told to`() {
        val spec = emitter(line, flame) { durationTicks = 40 }
        val longer = spec.with { periodTicks = 5 }
        assertEquals(40, longer.durationTicks)
        assertEquals(5, longer.periodTicks)
        assertEquals(1, spec.periodTicks)
    }
}
