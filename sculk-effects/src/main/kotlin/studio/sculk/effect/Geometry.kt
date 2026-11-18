package studio.sculk.effect

import studio.sculk.annotation.SculkExperimental
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A point, offset or scale in blocks, in double precision because effects are placed in world space.
 * Every component is finite. Minecraft's axes: +X east, +Y up, +Z south.
 */
@SculkExperimental
public data class Vec3d(public val x: Double, public val y: Double, public val z: Double) {
    init {
        require(x.isFinite() && y.isFinite() && z.isFinite()) { "a vector is finite, not ($x, $y, $z)" }
    }

    /** This vector with [other] added. */
    public fun plus(other: Vec3d): Vec3d = Vec3d(x + other.x, y + other.y, z + other.z)

    /** This vector with [other] taken away. */
    public fun minus(other: Vec3d): Vec3d = Vec3d(x - other.x, y - other.y, z - other.z)

    /** This vector with every component multiplied by [factor]. */
    public fun times(factor: Double): Vec3d = Vec3d(x * factor, y * factor, z * factor)

    /** This vector multiplied component by component with [other], as a non-uniform scale is. */
    public fun scaledBy(other: Vec3d): Vec3d = Vec3d(x * other.x, y * other.y, z * other.z)

    /** The distance from the origin, in blocks. */
    public val length: Double get() = sqrt(x * x + y * y + z * z)

    @SculkExperimental
    public companion object {
        public val ZERO: Vec3d = Vec3d(0.0, 0.0, 0.0)
        public val ONE: Vec3d = Vec3d(1.0, 1.0, 1.0)

        /** The same [value] on every axis, as for a uniform scale. */
        public fun of(value: Double): Vec3d = Vec3d(value, value, value)
    }
}

/**
 * A rotation, kept as a unit quaternion with a non-negative w so that equal rotations compare equal.
 * Build one from [x], [y], [z], [around] or [facing] and combine them with [then].
 */
@SculkExperimental
public class Rotation3d private constructor(public val x: Double, public val y: Double, public val z: Double, public val w: Double) {
    /** This rotation followed by [next]. */
    public fun then(next: Rotation3d): Rotation3d = multiply(next, this)

    /** [point] turned by this rotation about the origin. */
    public fun apply(point: Vec3d): Vec3d {
        // v' = v + w·t + q × t, where t = 2·(q × v): the quaternion sandwich without building matrices.
        val tx = 2 * (y * point.z - z * point.y)
        val ty = 2 * (z * point.x - x * point.z)
        val tz = 2 * (x * point.y - y * point.x)
        return Vec3d(
            point.x + w * tx + (y * tz - z * ty),
            point.y + w * ty + (z * tx - x * tz),
            point.z + w * tz + (x * ty - y * tx),
        )
    }

    /**
     * The rotation [fraction] of the way from this one to [to], along the shorter arc at constant
     * speed. A fraction outside 0 to 1 carries on past either end, as overshooting easings ask.
     */
    public fun slerp(to: Rotation3d, fraction: Double): Rotation3d {
        var dot = x * to.x + y * to.y + z * to.z + w * to.w
        val sign = if (dot < 0) -1.0 else 1.0
        dot *= sign
        if (dot > NEARLY_PARALLEL) {
            return quaternion(
                x + (sign * to.x - x) * fraction,
                y + (sign * to.y - y) * fraction,
                z + (sign * to.z - z) * fraction,
                w + (sign * to.w - w) * fraction,
            )
        }
        val angle = acos(dot.coerceAtMost(1.0))
        val sinAngle = sin(angle)
        val from = sin((1 - fraction) * angle) / sinAngle
        val toward = sign * sin(fraction * angle) / sinAngle
        return quaternion(x * from + to.x * toward, y * from + to.y * toward, z * from + to.z * toward, w * from + to.w * toward)
    }

    override fun equals(other: Any?): Boolean = other is Rotation3d && other.x == x && other.y == y && other.z == z && other.w == w

    override fun hashCode(): Int = ((x.hashCode() * 31 + y.hashCode()) * 31 + z.hashCode()) * 31 + w.hashCode()

    override fun toString(): String = "Rotation3d($x, $y, $z, $w)"

    @SculkExperimental
    public companion object {
        // Above this dot product the arc is too short for slerp's division; a normalised lerp is exact enough.
        private const val NEARLY_PARALLEL = 0.9995

        public val IDENTITY: Rotation3d = Rotation3d(0.0, 0.0, 0.0, 1.0)

        /** The rotation of quaternion ([x], [y], [z], [w]), normalised. Throws for a zero or non-finite quaternion. */
        public fun quaternion(x: Double, y: Double, z: Double, w: Double): Rotation3d {
            require(x.isFinite() && y.isFinite() && z.isFinite() && w.isFinite()) { "a quaternion is finite, not ($x, $y, $z, $w)" }
            val length = sqrt(x * x + y * y + z * z + w * w)
            require(length > 0.0) { "a rotation cannot be the zero quaternion" }
            val scale = (if (w < 0.0) -1.0 else 1.0) / length
            // Adding zero turns -0.0 into 0.0, which equals() treats alike but hashCode() would not.
            return Rotation3d(x * scale + 0.0, y * scale + 0.0, z * scale + 0.0, w * scale + 0.0)
        }

        /** [degrees] counter-clockwise around [axis], looking from its tip. Throws for a zero axis. */
        public fun around(axis: Vec3d, degrees: Double): Rotation3d {
            require(degrees.isFinite()) { "an angle is finite, not $degrees" }
            val length = axis.length
            require(length > 0.0) { "a rotation axis cannot be zero" }
            val half = Math.toRadians(degrees) / 2
            val s = sin(half) / length
            return quaternion(axis.x * s, axis.y * s, axis.z * s, cos(half))
        }

        /** [degrees] around the X axis: tilting forward or back. */
        public fun x(degrees: Double): Rotation3d = around(Vec3d(1.0, 0.0, 0.0), degrees)

        /** [degrees] around the Y axis: turning left or right. */
        public fun y(degrees: Double): Rotation3d = around(Vec3d(0.0, 1.0, 0.0), degrees)

        /** [degrees] around the Z axis: rolling sideways. */
        public fun z(degrees: Double): Rotation3d = around(Vec3d(0.0, 0.0, 1.0), degrees)

        /**
         * The rotation that turns +Z, a shape's forward, to where an entity with Minecraft's [yaw] and
         * [pitch] looks: yaw 0 faces south (+Z), 90 west (-X); positive pitch looks down.
         */
        public fun facing(yaw: Double, pitch: Double = 0.0): Rotation3d = x(pitch).then(y(-yaw))

        // The Hamilton product a * b: applying b first, then a.
        private fun multiply(a: Rotation3d, b: Rotation3d): Rotation3d = quaternion(
            a.w * b.x + a.x * b.w + a.y * b.z - a.z * b.y,
            a.w * b.y - a.x * b.z + a.y * b.w + a.z * b.x,
            a.w * b.z + a.x * b.y - a.y * b.x + a.z * b.w,
            a.w * b.w - a.x * b.x - a.y * b.y - a.z * b.z,
        )
    }
}

/**
 * Where a shape stands relative to its origin, applied as Minecraft applies a display's transform:
 * [scale] first, then [rotation], then [offset]. A scale may be zero or negative, which collapses or
 * mirrors the shape.
 */
@SculkExperimental
public data class Transform3d(
    public val offset: Vec3d = Vec3d.ZERO,
    public val rotation: Rotation3d = Rotation3d.IDENTITY,
    public val scale: Vec3d = Vec3d.ONE,
) {
    /** [point] scaled, rotated and offset. */
    public fun apply(point: Vec3d): Vec3d = rotation.apply(point.scaledBy(scale)).plus(offset)

    /** Whether this transform leaves every point where it is. */
    public val isIdentity: Boolean get() = offset == Vec3d.ZERO && rotation == Rotation3d.IDENTITY && scale == Vec3d.ONE

    @SculkExperimental
    public companion object {
        public val IDENTITY: Transform3d = Transform3d()
    }
}
