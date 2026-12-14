package studio.sculk.region

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

val PVP = RegionFlag.boolean("pvp")
val GREETING = RegionFlag.string("greeting")

class RegionIndexTest {
    private val index = RegionIndex()

    @Test
    fun `regions at a place come highest priority first and the highest that sets a flag decides it`() {
        index.put(
            Region(
                "world",
                Cuboid.between(OVERWORLD, -100, -64, -100, 100, 320, 100),
                priority = 0,
                flags = RegionFlags.build { set(PVP, true) },
            ),
        )
        index.put(
            Region(
                "spawn",
                Cuboid.between(OVERWORLD, -10, 0, -10, 10, 100, 10),
                priority = 10,
                flags = RegionFlags.build { set(PVP, false) },
            ),
        )
        index.put(
            Region("fountain", Sphere(OVERWORLD, 0, 64, 0, 3.0), priority = 10, flags = RegionFlags.build { set(GREETING, "Splash") }),
        )
        val here = index.at(OVERWORLD, 0.5, 64.0, 0.5)
        assertEquals(listOf("fountain", "spawn", "world"), here.names)
        assertEquals(false, here.flag(PVP))
        assertEquals("Splash", here.flag(GREETING))
        assertEquals(true, index.at(OVERWORLD, 50, 64, 50).flag(PVP))
        assertNull(index.at(OVERWORLD, 500, 64, 500).flag(PVP))
        assertTrue(index.at(NETHER, 0, 64, 0).isEmpty())
    }

    @Test
    fun `a region spanning many chunks is found without being filed under each`() {
        val continent = Region("continent", Cuboid.between(OVERWORLD, -20_000, -64, -20_000, 20_000, 320, 20_000))
        val plot = Region("plot", Cuboid.between(OVERWORLD, 5_000, 60, 5_000, 5_010, 80, 5_010), priority = 1)
        index.putAll(listOf(continent, plot))
        assertEquals(listOf("plot", "continent"), index.at(OVERWORLD, 5_005, 70, 5_005).names)
        assertEquals(listOf("continent"), index.at(OVERWORLD, -19_999, 0, 19_999).names)
        assertTrue(index.at(OVERWORLD, 20_001, 0, 0).isEmpty())
    }

    @Test
    fun `putting a region under an existing name replaces it everywhere`() {
        val before = Region("arena", Cuboid.between(OVERWORLD, 0, 0, 0, 10, 10, 10))
        val after = Region("arena", Cuboid.between(OVERWORLD, 100, 0, 100, 110, 10, 110))
        assertNull(index.put(before))
        assertSame(before, index.put(after))
        assertTrue(index.at(OVERWORLD, 5, 5, 5).isEmpty())
        assertEquals(listOf("arena"), index.at(OVERWORLD, 105, 5, 105).names)
        assertEquals(1, index.size)
    }

    @Test
    fun `removing and replacing all leave nothing of the old regions behind`() {
        index.put(Region("a", Cuboid.between(OVERWORLD, 0, 0, 0, 1, 1, 1)))
        index.put(Region("b", Cuboid.between(NETHER, 0, 0, 0, 1, 1, 1)))
        assertEquals("a", index.remove("a")?.name)
        assertNull(index.remove("a"))
        assertTrue(index.at(OVERWORLD, 0, 0, 0).isEmpty())
        index.replaceAll(listOf(Region("c", Cuboid.between(OVERWORLD, 0, 0, 0, 1, 1, 1))))
        assertEquals(listOf("c"), index.all().map { it.name })
        assertTrue(index.at(NETHER, 0, 0, 0).isEmpty())
        index.clear()
        assertEquals(0, index.size)
    }

    @Test
    fun `loading two regions with one name is refused`() {
        val twice = listOf(Region("x", Sphere(OVERWORLD, 0, 0, 0, 1.0)), Region("x", Sphere(OVERWORLD, 9, 0, 0, 1.0)))
        assertThrows<IllegalArgumentException> { index.replaceAll(twice) }
        assertThrows<IllegalArgumentException> { index.putAll(twice) }
    }

    @Test
    fun `the index answers every place as testing every region would`() {
        val random = Random(6210)
        val regions =
            List(60) { Region("r$it", randomShape(random, if (it % 5 == 0) NETHER else OVERWORLD), priority = random.nextInt(-2, 3)) }
        index.putAll(regions)
        repeat(4000) {
            val world = if (random.nextInt(5) == 0) NETHER else OVERWORLD
            val x = random.nextInt(-40, 40)
            val y = random.nextInt(-12, 12)
            val z = random.nextInt(-40, 40)
            val expected = regions.filter { it.world == world && it.shape.contains(x, y, z) }.sortedWith(RegionSet.ORDER)
            assertEquals(expected, index.at(world, x, y, z).toList(), "at $world $x $y $z")
        }
    }

    @Test
    fun `regions overlapping a shape are found as intersecting it`() {
        val random = Random(6211)
        val regions = List(40) { Region("r$it", randomShape(random)) }
        index.putAll(regions)
        repeat(200) {
            val probe = randomShape(random)
            val expected = regions.filter { it.shape.intersects(probe) }.map { it.name }.toSet()
            assertEquals(expected, index.intersecting(probe).names.toSet(), "$probe")
        }
    }

    @Test
    fun `readers on many threads see whole changes while a writer changes the index`() {
        val pool = Executors.newFixedThreadPool(4)
        val stop = CountDownLatch(1)
        val torn = AtomicInteger()
        repeat(3) {
            pool.execute {
                while (stop.count > 0) {
                    // Every version of the index holds both halves of the pair or neither.
                    val names = index.at(OVERWORLD, 0, 0, 0).names
                    if (names.size == 1) torn.incrementAndGet()
                }
            }
        }
        repeat(500) { round ->
            val shape = Cuboid.between(OVERWORLD, -round % 7, 0, 0, 1, 1, 1)
            index.replaceAll(listOf(Region("left", shape), Region("right", shape)))
            index.clear()
        }
        stop.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS))
        assertEquals(0, torn.get())
    }
}
