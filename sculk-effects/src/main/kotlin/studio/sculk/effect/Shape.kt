package studio.sculk.effect

import studio.sculk.annotation.SculkExperimental
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A set of points in blocks around an origin, one particle each when an emitter draws it. Immutable;
 * every transformation returns a new shape. The order of [points] is the order a pen draws them in
 * (see `EmitterBuilder.pointsPerFrame`): a line from start to end, a circle counter-clockwise from +X.
 *
 * Density is points per block: along a line or curve, points stand 1/density apart; on a surface,
 * they are spread so that neighbours stand about 1/density apart. A shape holds at most [MAX_POINTS].
 */
@SculkExperimental
public class Shape private constructor(points: List<Vec3d>) {
    public val points: List<Vec3d> = points.toList()

    init {
        require(this.points.isNotEmpty()) { "a shape has at least one point" }
        checkCount(this.points.size)
    }

    /** How many points the shape has. */
    public val size: Int get() = points.size

    /** This shape with [transform] applied to every point. */
    public fun transformed(transform: Transform3d): Shape = if (transform.isIdentity) this else Shape(points.map(transform::apply))

    /** This shape moved by [offset]. */
    public fun moved(offset: Vec3d): Shape = transformed(Transform3d(offset = offset))

    /** This shape turned about its origin. */
    public fun rotated(rotation: Rotation3d): Shape = transformed(Transform3d(rotation = rotation))

    /** This shape scaled about its origin by [factor] on every axis. */
    public fun scaled(factor: Double): Shape = transformed(Transform3d(scale = Vec3d.of(factor)))

    /** The points of this shape followed by those of [other]. Throws when together they exceed [MAX_POINTS]. */
    public fun plus(other: Shape): Shape = Shape(points + other.points)

    override fun equals(other: Any?): Boolean = other is Shape && other.points == points

    override fun hashCode(): Int = points.hashCode()

    override fun toString(): String = "Shape(${points.size} points)"

    @SculkExperimental
    public companion object {
        /** The most points one shape may hold, so a typo in a density cannot flood a server. */
        public const val MAX_POINTS: Int = 4096

        /** Four points per block: a clear line at ordinary viewing distances. */
        public const val DEFAULT_DENSITY: Double = 4.0

        /** A single point at the origin. */
        public val POINT: Shape = Shape(listOf(Vec3d.ZERO))

        /** These [points], in this order. */
        public fun of(points: Collection<Vec3d>): Shape = Shape(points.toList())

        /** A straight line from [from] to [to], both ends included. */
        public fun line(from: Vec3d, to: Vec3d, density: Double = DEFAULT_DENSITY): Shape {
            requireDensity(density)
            return Shape(segment(from, to, density))
        }

        /** A circle of [radius] in the horizontal plane through the origin, counter-clockwise from +X seen from above. */
        public fun circle(radius: Double, density: Double = DEFAULT_DENSITY): Shape = arc(radius, 0.0, 360.0, density)

        /**
         * Part of a circle of [radius] in the horizontal plane, from [fromDegrees] to [toDegrees]
         * measured from +X towards +Z, both ends included; a full turn or more is a closed circle
         * with no point repeated.
         */
        public fun arc(radius: Double, fromDegrees: Double, toDegrees: Double, density: Double = DEFAULT_DENSITY): Shape {
            requireRadius(radius)
            requireDensity(density)
            require(fromDegrees.isFinite() && toDegrees.isFinite()) { "an arc's angles are finite, not $fromDegrees and $toDegrees" }
            val sweep = Math.toRadians(toDegrees - fromDegrees)
            require(sweep != 0.0) { "an arc sweeps some angle; $fromDegrees to $toDegrees is a point" }
            val closed = abs(sweep) >= 2 * PI
            val length = (if (closed) 2 * PI else abs(sweep)) * radius
            val count = if (closed) pointCount(ceil(length * density), 3) else pointCount(ceil(length * density) + 1, 2)
            val start = Math.toRadians(fromDegrees)
            val step = if (closed) 2 * PI * sign(sweep) / count else sweep / (count - 1)
            return Shape(List(count) { i -> onCircle(radius, start + step * i) })
        }

        /** The outline of a regular polygon with [sides] corners on a circle of [radius], the first corner at +X. */
        public fun polygon(sides: Int, radius: Double, density: Double = DEFAULT_DENSITY): Shape {
            require(sides in 3..MAX_POINTS) { "a polygon has 3 to $MAX_POINTS sides, not $sides" }
            requireRadius(radius)
            requireDensity(density)
            val corners = List(sides) { i -> onCircle(radius, 2 * PI * i / sides) }
            val edges = corners.zipWithNext() + (corners.last() to corners.first())
            return Shape(edges.flatMap { (a, b) -> segment(a, b, density).dropLast(1) }.also { checkCount(it.size) })
        }

        /** The surface of a sphere of [radius] around the origin, points spread evenly over it. */
        public fun sphere(radius: Double, density: Double = DEFAULT_DENSITY): Shape {
            requireRadius(radius)
            requireDensity(density)
            val count = pointCount(ceil(4 * PI * radius * radius * density * density), 4)
            // A Fibonacci lattice: equal-area bands, each point turned by the golden angle from the last.
            val golden = PI * (3 - sqrt(5.0))
            return Shape(
                List(count) { i ->
                    val y = 1 - 2 * (i + 0.5) / count
                    val ring = sqrt(1 - y * y)
                    val angle = golden * i
                    Vec3d(radius * ring * cos(angle), radius * y, radius * ring * sin(angle))
                },
            )
        }

        /**
         * A spiral of [radius] rising [height] blocks over [turns] turns from the origin, starting at +X
         * and turning counter-clockwise seen from above. A negative height descends.
         */
        public fun helix(radius: Double, height: Double, turns: Double, density: Double = DEFAULT_DENSITY): Shape {
            requireRadius(radius)
            requireDensity(density)
            require(height.isFinite()) { "a helix has a finite height, not $height" }
            require(turns.isFinite() && turns > 0.0) { "a helix makes more than zero turns, not $turns" }
            val around = 2 * PI * radius * turns
            val count = pointCount(ceil(sqrt(around * around + height * height) * density) + 1, 2)
            return Shape(
                List(count) { i ->
                    val s = i.toDouble() / (count - 1)
                    onCircle(radius, 2 * PI * turns * s).plus(Vec3d(0.0, height * s, 0.0))
                },
            )
        }

        /** The twelve edges of a box [size] blocks across, centred on the origin: its eight corners first. */
        public fun cuboid(size: Vec3d, density: Double = DEFAULT_DENSITY): Shape {
            require(size.x > 0 && size.y > 0 && size.z > 0) { "a box is larger than zero on every axis, not $size" }
            requireDensity(density)
            val half = size.times(0.5)
            val signs = listOf(-1.0, 1.0)
            val corners = signs.flatMap { x -> signs.flatMap { y -> signs.map { z -> Vec3d(x * half.x, y * half.y, z * half.z) } } }
            // Two corners share an edge when they differ on exactly one axis.
            val edges = corners.indices
                .flatMap { a -> (a + 1 until corners.size).map { b -> corners[a] to corners[b] } }
                .filter { (a, b) -> listOf(a.x != b.x, a.y != b.y, a.z != b.z).count { it } == 1 }
            val inner = edges.flatMap { (a, b) -> segment(a, b, density).drop(1).dropLast(1) }
            checkCount(corners.size + inner.size)
            return Shape(corners + inner)
        }

        /** The twelve edges of a cube [edge] blocks across, centred on the origin. */
        public fun cube(edge: Double, density: Double = DEFAULT_DENSITY): Shape = cuboid(Vec3d.of(edge), density)

        private fun onCircle(radius: Double, angle: Double): Vec3d = Vec3d(radius * cos(angle), 0.0, radius * sin(angle))

        // Both ends included, points no further apart than 1/density.
        private fun segment(from: Vec3d, to: Vec3d, density: Double): List<Vec3d> {
            val delta = to.minus(from)
            val count = pointCount(ceil(delta.length * density) + 1, 2)
            return List(count) { i -> from.plus(delta.times(i.toDouble() / (count - 1))) }
        }

        // Checked as a double, before any conversion to Int could overflow and wrap a huge count to a small one.
        private fun pointCount(wanted: Double, minimum: Int): Int {
            require(wanted <= MAX_POINTS) {
                "a shape has at most $MAX_POINTS points, not ${"%.0f".format(wanted)}; lower its density or split it into several emitters"
            }
            return max(minimum, wanted.toInt())
        }

        private fun checkCount(count: Int) {
            require(count <= MAX_POINTS) {
                "a shape has at most $MAX_POINTS points, not $count; lower its density or split it into several emitters"
            }
        }

        private fun requireRadius(radius: Double) {
            require(radius.isFinite() && radius > 0.0) { "a radius is positive and finite, not $radius" }
        }

        private fun requireDensity(density: Double) {
            require(density.isFinite() && density > 0.0) { "a density is positive and finite points per block, not $density" }
        }
    }
}

/** At most [keep] of [items], spread evenly from the first so that a thinned shape keeps its outline. */
internal fun <T> thin(items: List<T>, keep: Int): List<T> {
    if (keep >= items.size) return items
    if (keep <= 0) return emptyList()
    return List(keep) { i -> items[((i.toLong() * items.size) / keep).toInt()] }
}
