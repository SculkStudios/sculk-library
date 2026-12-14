package studio.sculk.region

import org.bukkit.Location
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.WorldKey
import studio.sculk.world.BlockBox
import studio.sculk.world.ChunkArea
import studio.sculk.world.ChunkPosition
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * A set of blocks in one world: the area a [Region] covers, a selection, an arena's bounds. Every
 * shape holds whole blocks, so a point is inside exactly when the block holding it is: a [Cuboid]
 * from 0 to 10 holds x from 0.0 up to, but not including, 11.0, and holds x = -0.5, which is in
 * block -1, only when it reaches -1. In each column of blocks a shape holds one unbroken run, from
 * a lowest to a highest y.
 *
 * Immutable and free of the server: any thread, and usable in tests without one.
 */
@SculkExperimental
public sealed class RegionShape {
    /** The world the blocks are in. */
    public abstract val world: WorldKey

    /** The smallest cuboid holding every block of this shape. */
    public abstract val bounds: Cuboid

    /** How many blocks it holds, or [Long.MAX_VALUE] for more than a `Long` counts. */
    public abstract val volume: Long

    /** Whether it holds the block at [x], [y], [z] of its world. */
    public abstract fun contains(x: Int, y: Int, z: Int): Boolean

    /** Whether it holds the block containing the point [x], [y], [z] of its world; false for a coordinate that is not finite. */
    public fun contains(x: Double, y: Double, z: Double): Boolean =
        x.isFinite() && y.isFinite() && z.isFinite() && contains(floor(x).toInt(), floor(y).toInt(), floor(z).toInt())

    /** Whether it holds the block containing the point [x], [y], [z] of [world]. */
    public fun contains(world: WorldKey, x: Double, y: Double, z: Double): Boolean = world == this.world && contains(x, y, z)

    /** This shape moved by [dx], [dy], [dz] blocks. */
    public abstract fun shift(dx: Int, dy: Int, dz: Int): RegionShape

    /** Whether this shape and [other] hold a block in common; never for shapes in different worlds. */
    public fun intersects(other: RegionShape): Boolean {
        if (other.world != world) return false
        val overlap = bounds.intersection(other.bounds) ?: return false
        if (this is Cuboid && other is Cuboid) return true
        return !runs(overlap.minX, overlap.maxX, overlap.minZ, overlap.maxZ) { x, zFrom, zTo, yFrom, yTo ->
            (zFrom..zTo).none { z ->
                val span = other.span(x, z)
                spanBottom(span) <= spanTop(span) && spanBottom(span) <= yTo && yFrom <= spanTop(span)
            }
        }
    }

    /**
     * Calls [action] for every block it holds, without building a list: x ascending, then z, then
     * y. A large shape takes as long as it has blocks; [forEachColumn] visits each column once.
     */
    public fun forEachBlock(action: BlockVisitor) {
        runs(bounds.minX, bounds.maxX, bounds.minZ, bounds.maxZ) { x, zFrom, zTo, yFrom, yTo ->
            for (z in zFrom..zTo) for (y in yFrom..yTo) action.visit(x, y, z)
            true
        }
    }

    /** Calls [action] once for every column it holds a block in, with the lowest and highest y it holds there: x ascending, then z. */
    public fun forEachColumn(action: ColumnVisitor) {
        runs(bounds.minX, bounds.maxX, bounds.minZ, bounds.maxZ) { x, zFrom, zTo, yFrom, yTo ->
            for (z in zFrom..zTo) action.visit(x, z, yFrom, yTo)
            true
        }
    }

    /** Every chunk holding at least one of its blocks, z ascending, then x: what a chunk ticket for exactly this shape needs. */
    public open fun chunks(): List<ChunkPosition> {
        val marked = HashSet<Long>()
        runs(bounds.minX, bounds.maxX, bounds.minZ, bounds.maxZ) { x, zFrom, zTo, _, _ ->
            for (chunkZ in (zFrom shr 4)..(zTo shr 4)) marked += pack(x shr 4, chunkZ)
            true
        }
        return marked.map { ChunkPosition(it.toInt(), (it shr 32).toInt()) }.sortedWith(compareBy(ChunkPosition::z, ChunkPosition::x))
    }

    /** The rectangle of chunks under [bounds], which holds every chunk of [chunks] and may hold more. */
    public val chunkArea: ChunkArea get() = bounds.let { ChunkArea(it.minX shr 4, it.minZ shr 4, it.maxX shr 4, it.maxZ shr 4) }

    /**
     * Visits the runs of blocks this shape holds within columns [minX]..[maxX], [minZ]..[maxZ]: each
     * a line of columns at one x, from zFrom to zTo, all holding y from yFrom to yTo. Stops when
     * [visitor] returns false, and then returns false itself.
     */
    internal abstract fun runs(minX: Int, maxX: Int, minZ: Int, maxZ: Int, visitor: RunVisitor): Boolean

    /** The blocks it holds in column [x], [z], packed by [packSpan]; bottom above top when it holds none. */
    internal abstract fun span(x: Int, z: Int): Long

    internal fun interface RunVisitor {
        fun visit(x: Int, zFrom: Int, zTo: Int, yFrom: Int, yTo: Int): Boolean
    }

    internal companion object {
        val NO_SPAN: Long = packSpan(1, 0)

        fun packSpan(bottom: Int, top: Int): Long = (bottom.toLong() shl 32) or (top.toLong() and 0xFFFFFFFFL)

        fun spanBottom(span: Long): Int = (span shr 32).toInt()

        fun spanTop(span: Long): Int = span.toInt()

        fun pack(x: Int, z: Int): Long = (z.toLong() shl 32) or (x.toLong() and 0xFFFFFFFFL)

        /** The largest h of 0 or more with h² + [used] at most [squared], compared as [Sphere] and [Cylinder] compare; -1 for none. */
        fun reach(squared: Double, used: Long): Int {
            if (used.toDouble() > squared) return -1
            var h = sqrt(squared - used.toDouble()).toLong()
            while (((h + 1) * (h + 1) + used).toDouble() <= squared) h++
            while (h > 0 && (h * h + used).toDouble() > squared) h--
            return h.toInt()
        }

        fun times(a: Long, b: Long): Long = if (a != 0L && b > Long.MAX_VALUE / a) Long.MAX_VALUE else a * b

        fun plus(a: Long, b: Long): Long = if (a > Long.MAX_VALUE - b) Long.MAX_VALUE else a + b

        fun countRuns(shape: RegionShape): Long {
            var total = 0L
            val bounds = shape.bounds
            shape.runs(bounds.minX, bounds.maxX, bounds.minZ, bounds.maxZ) { _, zFrom, zTo, yFrom, yTo ->
                total = plus(total, times(zTo.toLong() - zFrom + 1, yTo.toLong() - yFrom + 1))
                true
            }
            return total
        }
    }
}

/** What [RegionShape.forEachBlock] calls for each block, with the block's coordinates. */
@SculkExperimental
public fun interface BlockVisitor {
    public fun visit(x: Int, y: Int, z: Int)
}

/** What [RegionShape.forEachColumn] calls for each column, with the lowest and highest y the shape holds there. */
@SculkExperimental
public fun interface ColumnVisitor {
    public fun visit(x: Int, z: Int, minY: Int, maxY: Int)
}

/**
 * The blocks from the minimum to the maximum corner of a world, both included: as a region of points,
 * x from [minX] up to, but not including, [maxX] + 1, and the same on y and z. Build one from two
 * corners in any order with [between].
 */
@SculkExperimental
public data class Cuboid(
    override val world: WorldKey,
    public val minX: Int,
    public val minY: Int,
    public val minZ: Int,
    public val maxX: Int,
    public val maxY: Int,
    public val maxZ: Int,
) : RegionShape() {
    init {
        require(minX <= maxX && minY <= maxY && minZ <= maxZ) { "A cuboid's minimum corner is below its maximum, but was $this." }
    }

    override val bounds: Cuboid get() = this

    override val volume: Long get() = times(times(maxX.toLong() - minX + 1, maxY.toLong() - minY + 1), maxZ.toLong() - minZ + 1)

    override fun contains(x: Int, y: Int, z: Int): Boolean = x in minX..maxX && y in minY..maxY && z in minZ..maxZ

    /** Whether every block of [other] is in this cuboid. */
    public fun contains(other: Cuboid): Boolean = other.world == world &&
        other.minX >= minX && other.maxX <= maxX && other.minY >= minY && other.maxY <= maxY && other.minZ >= minZ && other.maxZ <= maxZ

    override fun shift(dx: Int, dy: Int, dz: Int): Cuboid = Cuboid(world, minX + dx, minY + dy, minZ + dz, maxX + dx, maxY + dy, maxZ + dz)

    /**
     * This cuboid grown by [x] blocks east and west, [y] up and down and [z] north and south; a
     * negative amount shrinks it. Throws [IllegalArgumentException] when it would shrink past nothing.
     */
    public fun expand(x: Int, y: Int, z: Int): Cuboid = Cuboid(world, minX - x, minY - y, minZ - z, maxX + x, maxY + y, maxZ + z)

    /** This cuboid grown by [amount] blocks on every side, or shrunk for a negative amount; see the overload for each axis. */
    public fun expand(amount: Int): Cuboid = expand(amount, amount, amount)

    /** The smallest cuboid holding both this one and [other], as Bukkit's `BoundingBox.union` does. Throws for another world. */
    public fun union(other: Cuboid): Cuboid {
        require(other.world == world) { "Cuboids in $world and ${other.world} have no union." }
        return Cuboid(
            world,
            minOf(minX, other.minX),
            minOf(minY, other.minY),
            minOf(minZ, other.minZ),
            maxOf(maxX, other.maxX),
            maxOf(maxY, other.maxY),
            maxOf(maxZ, other.maxZ),
        )
    }

    /** The blocks this cuboid and [other] share, or null when they share none, as for cuboids in different worlds. */
    public fun intersection(other: Cuboid): Cuboid? {
        if (other.world != world) return null
        val lowX = maxOf(minX, other.minX)
        val lowY = maxOf(minY, other.minY)
        val lowZ = maxOf(minZ, other.minZ)
        val highX = minOf(maxX, other.maxX)
        val highY = minOf(maxY, other.maxY)
        val highZ = minOf(maxZ, other.maxZ)
        if (lowX > highX || lowY > highY || lowZ > highZ) return null
        return Cuboid(world, lowX, lowY, lowZ, highX, highY, highZ)
    }

    /** The same blocks as a `sculk-world` box, for `BlockEdits.fill`; the box carries no world. */
    public fun toBlockBox(): BlockBox = BlockBox(minX, minY, minZ, maxX, maxY, maxZ)

    override fun chunks(): List<ChunkPosition> = chunkArea.chunks()

    override fun runs(minX: Int, maxX: Int, minZ: Int, maxZ: Int, visitor: RunVisitor): Boolean {
        val fromZ = maxOf(minZ, this.minZ)
        val toZ = minOf(maxZ, this.maxZ)
        if (fromZ > toZ) return true
        for (x in maxOf(minX, this.minX)..minOf(maxX, this.maxX)) if (!visitor.visit(x, fromZ, toZ, minY, maxY)) return false
        return true
    }

    override fun span(x: Int, z: Int): Long = if (x in minX..maxX && z in minZ..maxZ) packSpan(minY, maxY) else NO_SPAN

    @SculkExperimental
    public companion object {
        /** The cuboid with corners [x1], [y1], [z1] and [x2], [y2], [z2] of [world], in any order. */
        public fun between(world: WorldKey, x1: Int, y1: Int, z1: Int, x2: Int, y2: Int, z2: Int): Cuboid =
            Cuboid(world, minOf(x1, x2), minOf(y1, y2), minOf(z1, z2), maxOf(x1, x2), maxOf(y1, y2), maxOf(z1, z2))

        /** The cuboid with the blocks at [a] and [b] as corners, in any order. Throws for corners in different worlds or none. */
        public fun between(a: Location, b: Location): Cuboid {
            val world = requireNotNull(a.world) { "A cuboid's corner needs a world: $a" }
            require(world == b.world) { "A cuboid's corners are in one world: $a, $b" }
            return between(WorldKey(world.key.asString()), a.blockX, a.blockY, a.blockZ, b.blockX, b.blockY, b.blockZ)
        }
    }
}

/**
 * The blocks within [radius] of the block at [centerX], [centerY], [centerZ], measured between block
 * positions: a block is inside when `dx² + dy² + dz² ≤ radius²`, so radius 0 is the centre block alone
 * and radius 1 adds its six neighbours. The centre is always inside.
 */
@SculkExperimental
public data class Sphere(
    override val world: WorldKey,
    public val centerX: Int,
    public val centerY: Int,
    public val centerZ: Int,
    public val radius: Double,
) : RegionShape() {
    init {
        require(radius.isFinite() && radius in 0.0..MAX_RADIUS) { "A sphere's radius is between 0 and $MAX_RADIUS, but was $radius." }
    }

    private val squared: Double get() = radius * radius

    override val bounds: Cuboid by lazy {
        val reach = reach(squared, 0)
        Cuboid(world, centerX - reach, centerY - reach, centerZ - reach, centerX + reach, centerY + reach, centerZ + reach)
    }

    override val volume: Long by lazy { countRuns(this) }

    override fun contains(x: Int, y: Int, z: Int): Boolean {
        val dx = x.toLong() - centerX
        val dy = y.toLong() - centerY
        val dz = z.toLong() - centerZ
        return (dx * dx + dy * dy + dz * dz).toDouble() <= squared
    }

    override fun shift(dx: Int, dy: Int, dz: Int): Sphere = copy(centerX = centerX + dx, centerY = centerY + dy, centerZ = centerZ + dz)

    /** This sphere with its radius grown by [by] blocks, or shrunk for a negative amount. Throws when the radius would fall below 0. */
    public fun expand(by: Double): Sphere = copy(radius = radius + by)

    override fun runs(minX: Int, maxX: Int, minZ: Int, maxZ: Int, visitor: RunVisitor): Boolean {
        val box = bounds
        for (x in maxOf(minX, box.minX)..minOf(maxX, box.maxX)) {
            val dx = x.toLong() - centerX
            val across = reach(squared, dx * dx)
            if (across < 0) continue
            for (z in maxOf(minZ, centerZ - across)..minOf(maxZ, centerZ + across)) {
                val dz = z.toLong() - centerZ
                val up = reach(squared, dx * dx + dz * dz)
                if (up >= 0 && !visitor.visit(x, z, z, centerY - up, centerY + up)) return false
            }
        }
        return true
    }

    override fun span(x: Int, z: Int): Long {
        val dx = x.toLong() - centerX
        val dz = z.toLong() - centerZ
        val up = reach(squared, dx * dx + dz * dz)
        return if (up < 0) NO_SPAN else packSpan(centerY - up, centerY + up)
    }

    @SculkExperimental
    public companion object {
        /** The largest radius a sphere or cylinder takes: the width of a world inside its largest border. */
        public const val MAX_RADIUS: Double = 30_000_000.0
    }
}

/**
 * An upright cylinder: the columns within [radius] of column [centerX], [centerZ], measured between
 * column positions as for a [Sphere], from [minY] to [maxY], both included.
 */
@SculkExperimental
public data class Cylinder(
    override val world: WorldKey,
    public val centerX: Int,
    public val centerZ: Int,
    public val radius: Double,
    public val minY: Int,
    public val maxY: Int,
) : RegionShape() {
    init {
        require(radius.isFinite() && radius in 0.0..Sphere.MAX_RADIUS) {
            "A cylinder's radius is between 0 and ${Sphere.MAX_RADIUS}, but was $radius."
        }
        require(minY <= maxY) { "A cylinder's bottom is not above its top, but was $minY to $maxY." }
    }

    private val squared: Double get() = radius * radius

    override val bounds: Cuboid by lazy {
        val reach = reach(squared, 0)
        Cuboid(world, centerX - reach, minY, centerZ - reach, centerX + reach, maxY, centerZ + reach)
    }

    override val volume: Long by lazy { countRuns(this) }

    override fun contains(x: Int, y: Int, z: Int): Boolean {
        if (y !in minY..maxY) return false
        val dx = x.toLong() - centerX
        val dz = z.toLong() - centerZ
        return (dx * dx + dz * dz).toDouble() <= squared
    }

    override fun shift(dx: Int, dy: Int, dz: Int): Cylinder =
        copy(centerX = centerX + dx, centerZ = centerZ + dz, minY = minY + dy, maxY = maxY + dy)

    /** This cylinder with its radius grown by [by] and its height by [vertical] at each end; negative amounts shrink it. */
    public fun expand(by: Double, vertical: Int = 0): Cylinder = copy(radius = radius + by, minY = minY - vertical, maxY = maxY + vertical)

    override fun runs(minX: Int, maxX: Int, minZ: Int, maxZ: Int, visitor: RunVisitor): Boolean {
        val box = bounds
        for (x in maxOf(minX, box.minX)..minOf(maxX, box.maxX)) {
            val dx = x.toLong() - centerX
            val across = reach(squared, dx * dx)
            if (across < 0) continue
            val fromZ = maxOf(minZ, centerZ - across)
            val toZ = minOf(maxZ, centerZ + across)
            if (fromZ <= toZ && !visitor.visit(x, fromZ, toZ, minY, maxY)) return false
        }
        return true
    }

    override fun span(x: Int, z: Int): Long {
        val dx = x.toLong() - centerX
        val dz = z.toLong() - centerZ
        return if ((dx * dx + dz * dz).toDouble() <= squared) packSpan(minY, maxY) else NO_SPAN
    }
}

/** A column of blocks, by its block x and z. */
@SculkExperimental
public data class ColumnPosition(public val x: Int, public val z: Int) {
    override fun toString(): String = "($x, $z)"
}

/**
 * An upright prism: the columns inside or on the edge of the polygon through [points], from [minY]
 * to [maxY], both included. The points are block columns joined in order, the last back to the
 * first, as a WorldEdit polygon selection is; the polygon may be concave, and where its edges cross,
 * a column is inside when a line from it crosses the edges an odd number of times. A column an edge
 * passes through exactly, a corner included, is inside, so the polygon through a rectangle's four
 * corners holds the same blocks as the [Cuboid] between them.
 */
@SculkExperimental
public class Polygon(override val world: WorldKey, points: List<ColumnPosition>, public val minY: Int, public val maxY: Int) :
    RegionShape() {
    /** The corners, in order. */
    public val points: List<ColumnPosition> = points.toList()

    init {
        require(this.points.size in 3..MAX_POINTS) { "A polygon has 3 to $MAX_POINTS points, but had ${this.points.size}." }
        require(minY <= maxY) { "A polygon's bottom is not above its top, but was $minY to $maxY." }
    }

    private val xs = IntArray(this.points.size) { this.points[it].x }
    private val zs = IntArray(this.points.size) { this.points[it].z }

    override val bounds: Cuboid = Cuboid(world, xs.min(), minY, zs.min(), xs.max(), maxY, zs.max())

    override val volume: Long by lazy { countRuns(this) }

    override fun contains(x: Int, y: Int, z: Int): Boolean = y in minY..maxY && containsColumn(x, z)

    /** Whether column [x], [z] is inside or on the edge of the polygon. */
    public fun containsColumn(x: Int, z: Int): Boolean {
        if (x < bounds.minX || x > bounds.maxX || z < bounds.minZ || z > bounds.maxZ) return false
        var inside = false
        val px = x.toLong()
        val pz = z.toLong()
        for (i in xs.indices) {
            val j = if (i + 1 == xs.size) 0 else i + 1
            val ax = xs[i].toLong()
            val az = zs[i].toLong()
            val bx = xs[j].toLong()
            val bz = zs[j].toLong()
            if (onEdge(ax, az, bx, bz, px, pz)) return true
            // Half-open on x, so a ray through a corner counts the corner once.
            if ((ax <= px) != (bx <= px)) {
                val run = bx - ax
                // (crossing z - z) * run, compared by sign: the edge crosses this column's line beyond z.
                val beyond = (az - pz) * run + (px - ax) * (bz - az)
                if (beyond != 0L && (beyond > 0) == (run > 0)) inside = !inside
            }
        }
        return inside
    }

    override fun shift(dx: Int, dy: Int, dz: Int): Polygon =
        Polygon(world, points.map { ColumnPosition(it.x + dx, it.z + dz) }, minY + dy, maxY + dy)

    /** The same columns from [minY] to [maxY]. */
    public fun withHeight(minY: Int, maxY: Int): Polygon = Polygon(world, points, minY, maxY)

    override fun runs(minX: Int, maxX: Int, minZ: Int, maxZ: Int, visitor: RunVisitor): Boolean {
        val crossings = ArrayList<Crossing>()
        val intervals = ArrayList<LongArray>()
        for (x in maxOf(minX, bounds.minX)..minOf(maxX, bounds.maxX)) {
            crossings.clear()
            intervals.clear()
            line(x, crossings, intervals)
            intervals.sortBy { it[0] }
            var from = Long.MIN_VALUE
            var to = Long.MIN_VALUE
            for (interval in intervals) {
                if (from != Long.MIN_VALUE && interval[0] <= to + 1) {
                    to = maxOf(to, interval[1])
                    continue
                }
                if (from != Long.MIN_VALUE && !emit(x, from, to, minZ, maxZ, visitor)) return false
                from = interval[0]
                to = interval[1]
            }
            if (from != Long.MIN_VALUE && !emit(x, from, to, minZ, maxZ, visitor)) return false
        }
        return true
    }

    private fun emit(x: Int, from: Long, to: Long, minZ: Int, maxZ: Int, visitor: RunVisitor): Boolean {
        val low = maxOf(from, minZ.toLong())
        val high = minOf(to, maxZ.toLong())
        return low > high || visitor.visit(x, low.toInt(), high.toInt(), minY, maxY)
    }

    private class Crossing(val at: Double, val floor: Long, val ceil: Long)

    /** The closed z intervals of line [x] inside or on the polygon, unmerged, consistent with [containsColumn]. */
    private fun line(x: Int, crossings: MutableList<Crossing>, intervals: MutableList<LongArray>) {
        val px = x.toLong()
        for (i in xs.indices) {
            val j = if (i + 1 == xs.size) 0 else i + 1
            val ax = xs[i].toLong()
            val az = zs[i].toLong()
            val bx = xs[j].toLong()
            val bz = zs[j].toLong()
            if (ax == px) intervals += longArrayOf(az, az)
            if (ax == px && bx == px) intervals += longArrayOf(minOf(az, bz), maxOf(az, bz))
            if ((ax <= px) != (bx <= px)) {
                // The crossing is az + num / run exactly; floor and ceil are taken exactly, the double only orders them.
                val run = bx - ax
                val num = (px - ax) * (bz - az)
                crossings += Crossing(az + num.toDouble() / run, az + Math.floorDiv(num, run), az - Math.floorDiv(-num, run))
            }
        }
        crossings.sortBy { it.at }
        for (k in 0 until crossings.size - 1 step 2) {
            val low = crossings[k].ceil
            val high = crossings[k + 1].floor
            if (low <= high) intervals += longArrayOf(low, high)
        }
    }

    override fun span(x: Int, z: Int): Long = if (containsColumn(x, z)) packSpan(minY, maxY) else NO_SPAN

    override fun equals(other: Any?): Boolean =
        other is Polygon && other.world == world && other.points == points && other.minY == minY && other.maxY == maxY

    override fun hashCode(): Int = ((world.hashCode() * 31 + points.hashCode()) * 31 + minY) * 31 + maxY

    override fun toString(): String = "Polygon(world=$world, points=$points, minY=$minY, maxY=$maxY)"

    @SculkExperimental
    public companion object {
        /** The most corners a polygon takes. */
        public const val MAX_POINTS: Int = 1024

        private fun onEdge(ax: Long, az: Long, bx: Long, bz: Long, px: Long, pz: Long): Boolean =
            (bx - ax) * (pz - az) == (bz - az) * (px - ax) && px in minOf(ax, bx)..maxOf(ax, bx) && pz in minOf(az, bz)..maxOf(az, bz)
    }
}
