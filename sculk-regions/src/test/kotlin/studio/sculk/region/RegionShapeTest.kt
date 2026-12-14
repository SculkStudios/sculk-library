package studio.sculk.region

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.execution.WorldKey
import studio.sculk.world.ChunkPosition
import kotlin.random.Random

internal val OVERWORLD = WorldKey("minecraft:overworld")
internal val NETHER = WorldKey("minecraft:the_nether")

/** Shapes small enough to check block by block, around the origin so negative coordinates and chunk -1 are covered. */
internal fun randomShape(random: Random, world: WorldKey = OVERWORLD): RegionShape {
    fun coordinate() = random.nextInt(-24, 24)
    return when (random.nextInt(4)) {
        0 -> Cuboid.between(world, coordinate(), random.nextInt(-4, 4), coordinate(), coordinate(), random.nextInt(-4, 4), coordinate())

        1 -> Sphere(world, coordinate(), random.nextInt(-3, 3), coordinate(), random.nextDouble(0.0, 9.0))

        2 -> Cylinder(world, coordinate(), coordinate(), random.nextDouble(0.0, 9.0), random.nextInt(-4, 0), random.nextInt(0, 4))

        else -> Polygon(
            world,
            List(random.nextInt(3, 8)) { ColumnPosition(coordinate(), coordinate()) },
            random.nextInt(-3, 0),
            random.nextInt(0, 3),
        )
    }
}

/** Every block in [shape]'s bounds that [RegionShape.contains] accepts: the reference every other answer is checked against. */
internal fun blocksOf(shape: RegionShape): Set<Triple<Int, Int, Int>> {
    val box = shape.bounds
    val blocks = HashSet<Triple<Int, Int, Int>>()
    for (x in box.minX..box.maxX) {
        for (y in box.minY..box.maxY) {
            for (z in box.minZ..box.maxZ) {
                if (shape.contains(x, y, z)) {
                    blocks +=
                        Triple(x, y, z)
                }
            }
        }
    }
    return blocks
}

class RegionShapeTest {
    @Test
    fun `a cuboid holds both corner blocks, so as points it reaches up to but not including max plus one`() {
        val cuboid = Cuboid.between(OVERWORLD, 10, 0, 10, 0, 5, 0)
        assertEquals(Cuboid(OVERWORLD, 0, 0, 0, 10, 5, 10), cuboid)
        assertTrue(cuboid.contains(0.0, 0.0, 0.0))
        assertTrue(cuboid.contains(10.999, 5.999, 10.999))
        assertFalse(cuboid.contains(11.0, 5.0, 10.0))
        assertFalse(cuboid.contains(-0.001, 0.0, 0.0))
        assertEquals(11L * 6 * 11, cuboid.volume)
    }

    @Test
    fun `a point at a negative coordinate is in the block below it, as Minecraft floors coordinates`() {
        val block = Cuboid.between(OVERWORLD, -1, -1, -1, -1, -1, -1)
        assertTrue(block.contains(-0.5, -0.5, -0.5))
        assertTrue(block.contains(-1.0, -1.0, -1.0))
        assertFalse(block.contains(0.0, -0.5, -0.5))
        assertFalse(block.contains(-1.0001, -0.5, -0.5))
    }

    @Test
    fun `a point that is not finite is in no shape`() {
        val cuboid = Cuboid.between(OVERWORLD, -10, -10, -10, 10, 10, 10)
        assertFalse(cuboid.contains(Double.NaN, 0.0, 0.0))
        assertFalse(cuboid.contains(0.0, Double.POSITIVE_INFINITY, 0.0))
    }

    @Test
    fun `a point in another world is not in the shape`() {
        val cuboid = Cuboid.between(OVERWORLD, 0, 0, 0, 5, 5, 5)
        assertTrue(cuboid.contains(OVERWORLD, 1.0, 1.0, 1.0))
        assertFalse(cuboid.contains(NETHER, 1.0, 1.0, 1.0))
    }

    @Test
    fun `a sphere of radius 0 holds its centre alone and radius 1 adds the six neighbours`() {
        assertEquals(setOf(Triple(3, -2, 7)), blocksOf(Sphere(OVERWORLD, 3, -2, 7, 0.0)))
        assertEquals(7L, Sphere(OVERWORLD, 0, 0, 0, 1.0).volume)
        assertEquals(19L, Sphere(OVERWORLD, 0, 0, 0, 1.5).volume)
    }

    @Test
    fun `a cylinder holds whole columns from its bottom to its top`() {
        val cylinder = Cylinder(OVERWORLD, 0, 0, 1.0, -2, 2)
        assertEquals(5L * 5, cylinder.volume)
        assertTrue(cylinder.contains(1, -2, 0))
        assertFalse(cylinder.contains(1, 3, 0))
        assertFalse(cylinder.contains(1, 0, 1))
    }

    @Test
    fun `a polygon through a rectangle's corners holds the same blocks as the cuboid between them`() {
        val polygon =
            Polygon(OVERWORLD, listOf(ColumnPosition(-3, -2), ColumnPosition(4, -2), ColumnPosition(4, 5), ColumnPosition(-3, 5)), 0, 3)
        val cuboid = Cuboid.between(OVERWORLD, -3, 0, -2, 4, 3, 5)
        assertEquals(blocksOf(cuboid), blocksOf(polygon))
        assertEquals(cuboid.volume, polygon.volume)
        assertEquals(cuboid, polygon.bounds)
    }

    @Test
    fun `a concave polygon leaves out the notch between its arms`() {
        // An L: the square 0..10 by 0..10 without its 5..10 by 5..10 corner.
        val l = Polygon(
            OVERWORLD,
            listOf(
                ColumnPosition(0, 0),
                ColumnPosition(10, 0),
                ColumnPosition(10, 5),
                ColumnPosition(5, 5),
                ColumnPosition(5, 10),
                ColumnPosition(0, 10),
            ),
            0,
            0,
        )
        assertTrue(l.containsColumn(2, 8))
        assertTrue(l.containsColumn(8, 2))
        assertTrue(l.containsColumn(5, 5))
        assertTrue(l.containsColumn(7, 5))
        assertFalse(l.containsColumn(6, 6))
        assertFalse(l.containsColumn(10, 10))
        assertEquals(11L * 11 - 5L * 5, l.volume)
    }

    @Test
    fun `a polygon holds every column its edges pass through exactly, corners included`() {
        val triangle = Polygon(OVERWORLD, listOf(ColumnPosition(0, 0), ColumnPosition(6, 0), ColumnPosition(0, 6)), 0, 0)
        assertTrue(triangle.containsColumn(0, 0))
        assertTrue(triangle.containsColumn(6, 0))
        assertTrue(triangle.containsColumn(3, 3))
        assertTrue(triangle.containsColumn(0, 6))
        assertFalse(triangle.containsColumn(4, 3))
        assertFalse(triangle.containsColumn(-1, 0))
    }

    @Test
    fun `a self-crossing polygon holds the columns a line from them crosses an odd number of times`() {
        val bowtie =
            Polygon(OVERWORLD, listOf(ColumnPosition(0, 0), ColumnPosition(8, 8), ColumnPosition(8, 0), ColumnPosition(0, 8)), 0, 0)
        assertTrue(bowtie.containsColumn(1, 4))
        assertTrue(bowtie.containsColumn(4, 4))
        assertFalse(bowtie.containsColumn(4, 1))
    }

    @Test
    fun `every shape visits exactly the blocks it contains, once each`() {
        val random = Random(6201)
        repeat(400) {
            val shape = randomShape(random)
            val visited = ArrayList<Triple<Int, Int, Int>>()
            shape.forEachBlock { x, y, z -> visited += Triple(x, y, z) }
            val expected = blocksOf(shape)
            assertEquals(expected, visited.toSet(), "$shape")
            assertEquals(visited.size, visited.toSet().size, "$shape visits a block twice")
            assertEquals(expected.size.toLong(), shape.volume, "$shape")
        }
    }

    @Test
    fun `columns report the lowest and highest block the shape holds there`() {
        val random = Random(6202)
        repeat(200) {
            val shape = randomShape(random)
            val columns = HashMap<Pair<Int, Int>, IntRange>()
            shape.forEachColumn { x, z, minY, maxY -> columns[x to z] = minY..maxY }
            val expected = blocksOf(shape).groupBy({ it.first to it.third }, { it.second }).mapValues { (_, ys) -> ys.min()..ys.max() }
            assertEquals(expected, columns, "$shape")
        }
    }

    @Test
    fun `a shape's bounds are the tightest cuboid around its blocks`() {
        val random = Random(6203)
        repeat(300) {
            val shape = randomShape(random)
            val blocks = blocksOf(shape)
            val tight = Cuboid(
                OVERWORLD,
                blocks.minOf { it.first },
                blocks.minOf { it.second },
                blocks.minOf { it.third },
                blocks.maxOf { it.first },
                blocks.maxOf { it.second },
                blocks.maxOf { it.third },
            )
            assertEquals(tight, shape.bounds, "$shape")
        }
    }

    @Test
    fun `a shape's chunks are exactly the chunks holding one of its blocks`() {
        val random = Random(6204)
        repeat(300) {
            val shape = randomShape(random)
            val expected = blocksOf(shape).map { ChunkPosition(it.first shr 4, it.third shr 4) }.toSet()
            assertEquals(expected, shape.chunks().toSet(), "$shape")
            assertEquals(shape.chunks().sortedWith(compareBy(ChunkPosition::z, ChunkPosition::x)), shape.chunks())
        }
    }

    @Test
    fun `two shapes intersect exactly when they share a block`() {
        val random = Random(6205)
        repeat(600) {
            val a = randomShape(random)
            val b = randomShape(random)
            val shared = blocksOf(a).intersect(blocksOf(b)).isNotEmpty()
            assertEquals(shared, a.intersects(b), "$a and $b")
            assertEquals(shared, b.intersects(a), "$b and $a")
        }
    }

    @Test
    fun `shapes in different worlds never intersect`() {
        val here = Cuboid.between(OVERWORLD, 0, 0, 0, 10, 10, 10)
        assertFalse(here.intersects(here.copy(world = NETHER)))
    }

    @Test
    fun `shifting a shape moves every block it holds by the same amount`() {
        val random = Random(6206)
        repeat(200) {
            val shape = randomShape(random)
            val moved = shape.shift(17, -3, -40)
            assertEquals(blocksOf(shape).map { Triple(it.first + 17, it.second - 3, it.third - 40) }.toSet(), blocksOf(moved), "$shape")
        }
    }

    @Test
    fun `cuboids expand on every side, union to their bounds and intersect to their overlap`() {
        val a = Cuboid.between(OVERWORLD, 0, 0, 0, 4, 4, 4)
        assertEquals(Cuboid(OVERWORLD, -1, -2, -3, 5, 6, 7), a.expand(1, 2, 3))
        assertEquals(Cuboid(OVERWORLD, 1, 1, 1, 3, 3, 3), a.expand(-1))
        assertThrows<IllegalArgumentException> { a.expand(-3) }
        val b = Cuboid.between(OVERWORLD, 3, -5, 3, 9, 2, 9)
        assertEquals(Cuboid(OVERWORLD, 0, -5, 0, 9, 4, 9), a.union(b))
        assertEquals(Cuboid(OVERWORLD, 3, 0, 3, 4, 2, 4), a.intersection(b))
        assertNull(a.intersection(a.shift(5, 0, 0)))
        assertNull(a.intersection(a.copy(world = NETHER)))
        assertTrue(a.union(b).contains(a))
        assertThrows<IllegalArgumentException> { a.union(a.copy(world = NETHER)) }
    }

    @Test
    fun `spheres and cylinders grow by their radius`() {
        assertEquals(7L, Sphere(OVERWORLD, 0, 0, 0, 0.0).expand(1.0).volume)
        val cylinder = Cylinder(OVERWORLD, 0, 0, 0.0, 0, 0).expand(1.0, vertical = 1)
        assertEquals(5L * 3, cylinder.volume)
    }

    @Test
    fun `a huge cuboid counts its volume without overflow and saturates past a long`() {
        val world = Cuboid(OVERWORLD, -30_000_000, -64, -30_000_000, 30_000_000, 319, 30_000_000)
        assertEquals(60_000_001L * 384 * 60_000_001L, world.volume)
        assertEquals(
            Long.MAX_VALUE,
            Cuboid(OVERWORLD, Int.MIN_VALUE, Int.MIN_VALUE, Int.MIN_VALUE, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE).volume,
        )
    }

    @Test
    fun `a huge polygon counts its blocks by lines rather than block by block`() {
        val square = Polygon(
            OVERWORLD,
            listOf(
                ColumnPosition(-100_000, -100_000),
                ColumnPosition(100_000, -100_000),
                ColumnPosition(100_000, 100_000),
                ColumnPosition(-100_000, 100_000),
            ),
            0,
            9,
        )
        assertEquals(200_001L * 200_001L * 10, square.volume)
    }

    @Test
    fun `invalid shapes are refused when built`() {
        assertThrows<IllegalArgumentException> { Cuboid(OVERWORLD, 1, 0, 0, 0, 0, 0) }
        assertThrows<IllegalArgumentException> { Sphere(OVERWORLD, 0, 0, 0, -1.0) }
        assertThrows<IllegalArgumentException> { Sphere(OVERWORLD, 0, 0, 0, Double.NaN) }
        assertThrows<IllegalArgumentException> { Cylinder(OVERWORLD, 0, 0, 1.0, 5, 4) }
        assertThrows<IllegalArgumentException> { Polygon(OVERWORLD, listOf(ColumnPosition(0, 0), ColumnPosition(1, 1)), 0, 0) }
        assertThrows<IllegalArgumentException> { Polygon(OVERWORLD, List(3) { ColumnPosition(it, 0) }, 1, 0) }
    }

    @Test
    fun `a cuboid becomes the same blocks as a world block box and chunk area`() {
        val cuboid = Cuboid.between(OVERWORLD, -17, 0, 15, 16, 10, 33)
        val box = cuboid.toBlockBox()
        assertEquals(cuboid.volume, box.volume)
        assertEquals(cuboid.chunkArea.chunks(), cuboid.chunks())
        assertEquals(ChunkPosition(-2, 0), cuboid.chunks().first())
    }
}
