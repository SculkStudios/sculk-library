package studio.sculk.region

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.getOrThrow
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.random.Random

class RegionConfigTest {
    @TempDir
    lateinit var directory: Path

    private enum class Mode { SURVIVAL, ADVENTURE }

    private val mode = RegionFlag.enum<Mode>("game-mode")
    private val maxPlayers = RegionFlag.int("max-players", 1..100)
    private val blocked = RegionFlag.strings("blocked-commands")
    private val flags = listOf(PVP, GREETING, mode, maxPlayers, blocked)

    private fun failure(result: SculkResult<*>): String = (result as SculkFailure).message

    @Test
    fun `each shape reads from the section an operator writes`() {
        val read = RegionConfig.readAll(
            mapOf(
                "spawn" to
                    mapOf(
                        "shape" to "cuboid",
                        "world" to "minecraft:overworld",
                        "min" to listOf(50L, 320L, 50L),
                        "max" to listOf(-50L, -64L, -50L),
                    ),
                "arena" to mapOf("Shape" to "SPHERE", "world" to "overworld", "center" to "200, 70, 0", "radius" to 30L),
                "pit" to
                    mapOf(
                        "shape" to "cylinder",
                        "world" to "minecraft:overworld",
                        "center" to listOf(0L, 400L),
                        "radius" to 12.5,
                        "min_y" to 0L,
                        "maxY" to 80L,
                    ),
                "plot" to mapOf(
                    "shape" to "polygon",
                    "world" to "minecraft:the_nether",
                    "points" to listOf(listOf(0L, 0L), listOf(20L, 0L), "20 10", listOf(0L, 20L)),
                    "min-y" to -64L,
                    "max-y" to 320L,
                ),
            ),
            flags,
        ).getOrThrow()
        assertEquals(
            listOf(
                Cuboid(OVERWORLD, -50, -64, -50, 50, 320, 50),
                Sphere(OVERWORLD, 200, 70, 0, 30.0),
                Cylinder(OVERWORLD, 0, 400, 12.5, 0, 80),
                Polygon(
                    NETHER,
                    listOf(ColumnPosition(0, 0), ColumnPosition(20, 0), ColumnPosition(20, 10), ColumnPosition(0, 20)),
                    -64,
                    320,
                ),
            ),
            read.map { it.shape },
        )
        assertEquals(listOf("spawn", "arena", "pit", "plot"), read.map { it.name })
    }

    @Test
    fun `a cuboid's corners may be called from and to`() {
        val section = mapOf("shape" to "cuboid", "world" to "minecraft:overworld", "from" to listOf(1L, 2L, 3L), "to" to listOf(4L, 5L, 6L))
        assertEquals(Cuboid(OVERWORLD, 1, 2, 3, 4, 5, 6), ShapeConfig.read(section).getOrThrow())
    }

    @Test
    fun `flags read with their own types and a priority defaults to zero`() {
        val region = RegionConfig.read(
            "spawn",
            mapOf(
                "shape" to "sphere",
                "world" to "minecraft:overworld",
                "center" to listOf(0L, 64L, 0L),
                "radius" to 5L,
                "flags" to
                    mapOf(
                        "pvp" to "off",
                        "greeting" to "<primary>Hi",
                        "game-mode" to "Adventure",
                        "max-players" to 12L,
                        "blocked-commands" to listOf("tpa", "home"),
                    ),
            ),
            flags,
        ).getOrThrow()
        assertEquals(0, region.priority)
        assertEquals(false, region.flag(PVP))
        assertEquals("<primary>Hi", region.flag(GREETING))
        assertEquals(Mode.ADVENTURE, region.flag(mode))
        assertEquals(12, region.flag(maxPlayers))
        assertEquals(listOf("tpa", "home"), region.flag(blocked))
    }

    @Test
    fun `every region written reads back equal`() {
        val random = Random(6220)
        repeat(200) { n ->
            val region = Region(
                "r$n",
                randomShape(random, if (n % 2 == 0) OVERWORLD else NETHER),
                priority = random.nextInt(-5, 5),
                flags = RegionFlags.build {
                    if (random.nextBoolean()) set(PVP, random.nextBoolean())
                    if (random.nextBoolean()) set(maxPlayers, random.nextInt(1, 100))
                    if (random.nextBoolean()) set(mode, Mode.SURVIVAL)
                    if (random.nextBoolean()) set(blocked, listOf("a", "b"))
                },
            )
            assertEquals(region, RegionConfig.read(region.name, RegionConfig.write(region), flags).getOrThrow())
        }
    }

    @Test
    fun `a flag the plugin does not declare is an error naming the ones it does`() {
        val section =
            mapOf(
                "shape" to "sphere",
                "world" to "minecraft:overworld",
                "center" to "0 0 0",
                "radius" to 1L,
                "flags" to mapOf("pvpp" to true),
            )
        val message = failure(RegionConfig.read("spawn", section, flags))
        assertTrue("pvpp" in message && "pvp" in message && "max-players" in message, message)
    }

    @Test
    fun `a flag value of the wrong type is an error naming what the flag takes`() {
        val section =
            mapOf(
                "shape" to "sphere",
                "world" to "minecraft:overworld",
                "center" to "0 0 0",
                "radius" to 1L,
                "flags" to mapOf("max-players" to 500L),
            )
        assertTrue("from 1 to 100" in failure(RegionConfig.read("spawn", section, flags)))
    }

    @Test
    fun `an unknown key, a missing key and a bad shape are errors naming the key`() {
        val base = mapOf("shape" to "cuboid", "world" to "minecraft:overworld", "min" to "0 0 0", "max" to "1 1 1")
        assertTrue("colour" in failure(ShapeConfig.read(base + ("colour" to "red"))))
        assertTrue("max" in failure(ShapeConfig.read(base - "max")))
        assertTrue("cuboid, sphere, cylinder or polygon" in failure(ShapeConfig.read(base + ("shape" to "cone"))))
        assertTrue("min" in failure(ShapeConfig.read(base + ("min" to "0 0"))))
        assertTrue(
            "radius" in
                failure(
                    ShapeConfig.read(mapOf("shape" to "sphere", "world" to "minecraft:overworld", "center" to "0 0 0", "radius" to -1L)),
                ),
        )
        assertTrue("Spawn" in failure(RegionConfig.read("Spawn", base, flags)))
    }

    @Test
    fun `regions saved to a file load back, and the file keeps its other keys`() {
        val file = directory.resolve("regions.yml")
        file.writeText("# Arenas for the event\nregions: {}\n")
        val regions = listOf(
            Region(
                "spawn",
                Cuboid.between(OVERWORLD, -50, -64, -50, 50, 320, 50),
                priority = 10,
                flags = RegionFlags.build { set(PVP, false) },
            ),
            Region("arena", Sphere(OVERWORLD, 200, 70, 0, 30.0), flags = RegionFlags.build { set(GREETING, "<primary>Fight!") }),
        )
        RegionConfig.save(file, regions).getOrThrow()
        assertTrue("# Arenas for the event" in file.readText(), file.readText())
        assertEquals(regions, RegionConfig.load(file, flags).getOrThrow())
    }

    @Test
    fun `a missing file loads as no regions`() {
        assertEquals(emptyList<Region>(), RegionConfig.load(directory.resolve("new.yml"), flags).getOrThrow())
    }
}
