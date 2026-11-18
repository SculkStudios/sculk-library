package studio.sculk.effect

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.effect.Fixtures.near

/** Vectors, rotations and transforms in world space: the maths every shape and frame rests on. */
class GeometryTest {
    private fun assertNear(expected: Vec3d, actual: Vec3d) {
        assertTrue(near(expected, actual)) { "expected $expected, was $actual" }
    }

    @Test
    fun `a vector refuses components that are not finite`() {
        assertThrows<IllegalArgumentException> { Vec3d(Double.NaN, 0.0, 0.0) }
        assertThrows<IllegalArgumentException> { Vec3d(0.0, Double.NEGATIVE_INFINITY, 0.0) }
        assertEquals(Vec3d(2.0, 4.0, 6.0), Vec3d(1.0, 2.0, 3.0).times(2.0))
        assertEquals(Vec3d(2.0, 6.0, 12.0), Vec3d(1.0, 2.0, 3.0).scaledBy(Vec3d(2.0, 3.0, 4.0)))
        assertEquals(5.0, Vec3d(3.0, 4.0, 0.0).length)
    }

    @Test
    fun `a rotation turns counter-clockwise around its axis seen from the tip`() {
        assertNear(Vec3d(0.0, 0.0, -1.0), Rotation3d.y(90.0).apply(Vec3d(1.0, 0.0, 0.0)))
        assertNear(Vec3d(0.0, 1.0, 0.0), Rotation3d.z(90.0).apply(Vec3d(1.0, 0.0, 0.0)))
        assertNear(Vec3d(0.0, 0.0, 1.0), Rotation3d.x(90.0).apply(Vec3d(0.0, 1.0, 0.0)))
    }

    @Test
    fun `equal rotations compare equal whatever quaternion sign or scale built them`() {
        assertEquals(Rotation3d.IDENTITY, Rotation3d.quaternion(0.0, 0.0, 0.0, 7.0))
        assertEquals(Rotation3d.quaternion(0.0, 1.0, 0.0, 1.0), Rotation3d.quaternion(0.0, -1.0, 0.0, -1.0))
        assertThrows<IllegalArgumentException> { Rotation3d.quaternion(0.0, 0.0, 0.0, 0.0) }
        assertThrows<IllegalArgumentException> { Rotation3d.around(Vec3d.ZERO, 10.0) }
    }

    @Test
    fun `rotations compose in the order they are applied`() {
        val point = Vec3d(1.0, 0.0, 0.0)
        assertNear(Rotation3d.x(90.0).apply(Rotation3d.y(90.0).apply(point)), Rotation3d.y(90.0).then(Rotation3d.x(90.0)).apply(point))
        assertNotEquals(Rotation3d.y(90.0).then(Rotation3d.x(90.0)), Rotation3d.x(90.0).then(Rotation3d.y(90.0)))
    }

    @Test
    fun `facing turns a shape's forward to where a Minecraft entity looks`() {
        val forward = Vec3d(0.0, 0.0, 1.0)
        assertNear(Vec3d(0.0, 0.0, 1.0), Rotation3d.facing(0.0).apply(forward))
        assertNear(Vec3d(-1.0, 0.0, 0.0), Rotation3d.facing(90.0).apply(forward))
        assertNear(Vec3d(1.0, 0.0, 0.0), Rotation3d.facing(-90.0).apply(forward))
        assertNear(Vec3d(0.0, -1.0, 0.0), Rotation3d.facing(0.0, pitch = 90.0).apply(forward))
    }

    @Test
    fun `slerp moves at constant angular speed along the shorter arc`() {
        val point = Vec3d(1.0, 0.0, 0.0)
        assertNear(Rotation3d.y(45.0).apply(point), Rotation3d.IDENTITY.slerp(Rotation3d.y(90.0), 0.5).apply(point))
        assertNear(Rotation3d.y(30.0).apply(point), Rotation3d.IDENTITY.slerp(Rotation3d.y(90.0), 1.0 / 3).apply(point))
        // 270 degrees one way is 90 the other; the shorter arc passes -45.
        assertNear(Rotation3d.y(-45.0).apply(point), Rotation3d.IDENTITY.slerp(Rotation3d.y(270.0), 0.5).apply(point))
        assertNear(Rotation3d.y(1.0).apply(point), Rotation3d.y(1.0).slerp(Rotation3d.y(1.0), 0.5).apply(point))
    }

    @Test
    fun `a transform scales, then rotates, then offsets`() {
        val transform = Transform3d(offset = Vec3d(10.0, 0.0, 0.0), rotation = Rotation3d.y(90.0), scale = Vec3d(2.0, 1.0, 1.0))
        assertNear(Vec3d(10.0, 0.0, -2.0), transform.apply(Vec3d(1.0, 0.0, 0.0)))
        assertTrue(Transform3d.IDENTITY.isIdentity)
    }
}
