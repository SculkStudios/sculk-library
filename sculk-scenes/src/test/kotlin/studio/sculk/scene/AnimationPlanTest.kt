package studio.sculk.scene

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.effect.Easing
import studio.sculk.effect.Interpolator
import studio.sculk.effect.Loop
import studio.sculk.effect.Track
import studio.sculk.effect.track
import kotlin.math.abs

/** What an animation writes, and when, so the client's own interpolation does the rest. */
class AnimationPlanTest {
    private val low = Transform(translation = Vec3(0f, 0f, 0f))
    private val high = Transform(translation = Vec3(0f, 2f, 0f))

    private fun bob(loop: Loop, easing: Easing = Easing.LINEAR, blend: Interpolator<Transform> = Transform.INTERPOLATOR): Track<Transform> =
        track(blend) {
            this.loop = loop
            at(0, low)
            at(20, high, easing)
        }

    private fun y(move: AnimationMove?): Float = requireNotNull(move).value.translation.y

    @Test
    fun `a linear segment blended as the client blends is one write over the whole segment`() {
        val plan = AnimationPlan(bob(Loop.ONCE), step = 2)
        val first = requireNotNull(plan.next(0))
        assertEquals(20, first.ticks)
        assertTrue(abs(y(first) - 2f) < 1e-4, "it heads for the end of the segment: $first")
        assertNull(plan.next(20), "a track played once ends at its last keyframe")
    }

    @Test
    fun `an eased segment is sampled every step`() {
        val plan = AnimationPlan(bob(Loop.ONCE, Easing.IN_QUAD), step = 4)
        val first = requireNotNull(plan.next(0))
        assertEquals(4, first.ticks)
        assertTrue(abs(y(first) - 2f * 0.04f) < 1e-4, "a fifth of the way in, a twenty-fifth of the way up: $first")
        assertEquals(4, requireNotNull(plan.next(16)).ticks)
    }

    @Test
    fun `a track blended differently from the client is sampled every step even when linear`() {
        val own = Interpolator<Transform> { from, to, f -> if (f < 0.5) from else to }
        assertEquals(2, requireNotNull(AnimationPlan(bob(Loop.ONCE, blend = own), step = 2).next(0)).ticks)
    }

    @Test
    fun `a repeating track snaps back at each wrap when it ends elsewhere than it starts`() {
        val plan = AnimationPlan(bob(Loop.REPEAT), step = 2)
        assertEquals(AnimationMove(low, 0), plan.next(20))
        val again = requireNotNull(plan.next(21))
        assertEquals(19, again.ticks)
        assertTrue(abs(y(again) - 2f) < 1e-4)
    }

    @Test
    fun `a ping-pong track glides back down without a jump`() {
        val plan = AnimationPlan(bob(Loop.PING_PONG), step = 2)
        val down = requireNotNull(plan.next(20))
        assertEquals(20, down.ticks)
        assertTrue(abs(y(down)) < 1e-4, "it heads back to the start: $down")
    }

    @Test
    fun `a constant track is written once`() {
        val plan = AnimationPlan(Track.constant(high), step = 2)
        assertEquals(AnimationMove(high, 0), plan.next(0))
        assertNull(plan.next(1))
    }

    @Test
    fun `a step below one tick is refused`() {
        assertThrows<IllegalArgumentException> { AnimationPlan(bob(Loop.ONCE), step = 0) }
    }

    @Test
    fun `the transform blend moves along straight lines and turns along the shorter arc`() {
        val from = Transform(translation = Vec3(0f, 0f, 0f), rotation = Rotation.y(0f))
        val to = Transform(translation = Vec3(4f, 0f, 0f), scale = Vec3.of(3f), rotation = Rotation.y(90f))
        val half = Transform.INTERPOLATOR.interpolate(from, to, 0.5)
        assertEquals(Vec3(2f, 0f, 0f), half.translation)
        assertEquals(Vec3.of(2f), half.scale)
        val expected = Rotation.y(45f)
        assertTrue(abs(half.rotation.y - expected.y) < 1e-5 && abs(half.rotation.w - expected.w) < 1e-5, "${half.rotation} vs $expected")
    }
}
