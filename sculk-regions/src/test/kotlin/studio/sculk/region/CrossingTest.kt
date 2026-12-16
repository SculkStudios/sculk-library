package studio.sculk.region

import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerJoinEvent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.event.listen
import studio.sculk.event.observe
import studio.sculk.region.testing.FakeRegions
import studio.sculk.testkit.FakeRuntime
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** A player as far as the fake looks: an id and a name. */
internal fun player(name: String): Player {
    val id = UUID.nameUUIDFromBytes(name.toByteArray())
    return Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { proxy, method, args ->
        when (method.name) {
            "getUniqueId" -> id
            "getName" -> name
            "hashCode" -> id.hashCode()
            "equals" -> proxy === args?.firstOrNull()
            "toString" -> name
            else -> throw UnsupportedOperationException("the test player has no ${method.name}")
        }
    } as Player
}

class CrossingTest {
    private val runtime = FakeRuntime().apply { start() }
    private val regions = FakeRegions(runtime.scope)
    private val daisy = player("Daisy")
    private val seen = CopyOnWriteArrayList<String>()

    private val spawn = Region("spawn", Cuboid.between(OVERWORLD, -10, 0, -10, 10, 100, 10), priority = 5)
    private val fountain = Region("fountain", Sphere(OVERWORLD, 0, 64, 0, 2.0), priority = 10)

    init {
        regions.index.putAll(listOf(spawn, fountain))
        regions.events.listen<RegionCrossing> { seen += "${it::class.simpleName} ${it.region.name} ${it.cause}" }
    }

    @AfterEach
    fun close() {
        runtime.close()
    }

    @Test
    fun `walking in fires one entry per region and walking within fires nothing`() {
        regions.join(daisy, OVERWORLD, 50.0, 64.0, 0.0)
        assertTrue(regions.move(daisy, OVERWORLD, 5.0, 64.0, 0.0))
        assertTrue(regions.move(daisy, OVERWORLD, 6.0, 64.0, 0.0))
        assertEquals(listOf("RegionEntered spawn MOVE"), seen)
        assertEquals(listOf("spawn"), regions.regions(daisy).names)
    }

    @Test
    fun `a move that crosses several boundaries leaves first, then enters, highest priority first`() {
        regions.join(daisy, OVERWORLD, 0.5, 64.0, 0.5)
        seen.clear()
        regions.move(daisy, OVERWORLD, 500.0, 64.0, 0.0, CrossingCause.TELEPORT)
        regions.move(daisy, OVERWORLD, 0.5, 64.0, 0.5, CrossingCause.TELEPORT)
        assertEquals(
            listOf(
                "RegionLeft fountain TELEPORT",
                "RegionLeft spawn TELEPORT",
                "RegionEntered fountain TELEPORT",
                "RegionEntered spawn TELEPORT",
            ),
            seen,
        )
    }

    @Test
    fun `a refused entry keeps the player where they were and fires none of the move's later crossings`() {
        regions.join(daisy, OVERWORLD, 50.0, 64.0, 0.0)
        regions.events.listen<RegionEntered> { if (it.region == fountain) it.isCancelled = true }
        assertFalse(regions.move(daisy, OVERWORLD, 0.5, 64.0, 0.5))
        assertTrue(regions.regions(daisy).isEmpty())
        assertEquals(listOf("RegionEntered fountain MOVE"), seen)
        assertTrue(regions.move(daisy, OVERWORLD, 60.0, 64.0, 0.0))
    }

    @Test
    fun `a nested teleport stays the current position when a later index change reexamines the player`() {
        regions.join(daisy, OVERWORLD, 50.0, 64.0, 0.0)
        regions.events.listen<RegionEntered> {
            if (it.cause == CrossingCause.MOVE) regions.move(daisy, OVERWORLD, 100.0, 64.0, 0.0, CrossingCause.TELEPORT)
        }
        regions.move(daisy, OVERWORLD, 5.0, 64.0, 0.0)
        assertTrue(regions.regions(daisy).isEmpty())
        regions.index.put(Region("shop", Sphere(OVERWORLD, 100, 64, 0, 2.0)))
        assertEquals(listOf("shop"), regions.regions(daisy).names)
    }

    @Test
    fun `an index edit by an observer reexamines the player at the committed destination`() {
        regions.join(daisy, OVERWORLD, 50.0, 64.0, 0.0)
        regions.events.observe<RegionEntered> { if (it.region == spawn) regions.index.put(spawn.copy(name = "shop")) }
        assertTrue(regions.move(daisy, OVERWORLD, 5.0, 64.0, 0.0))
        assertEquals(listOf("RegionEntered spawn MOVE", "RegionEntered shop REGIONS_CHANGED"), seen)
        assertEquals(listOf("shop", "spawn"), regions.regions(daisy).names)
    }

    @Test
    fun `an entry listener that changes the destination causes only the new entry to be decided too`() {
        regions.join(daisy, OVERWORLD, 50.0, 64.0, 0.0)
        regions.events.listen<RegionEntered> { if (it.region == spawn) regions.index.put(spawn.copy(name = "shop")) }
        assertTrue(regions.move(daisy, OVERWORLD, 5.0, 64.0, 0.0))
        assertEquals(listOf("RegionEntered spawn MOVE", "RegionEntered shop MOVE"), seen)
        assertEquals(listOf("shop", "spawn"), regions.regions(daisy).names)
    }

    @Test
    fun `a refused exit keeps the player inside`() {
        regions.join(daisy, OVERWORLD, 5.0, 64.0, 5.0)
        regions.events.listen<RegionLeft> { it.isCancelled = true }
        assertFalse(regions.move(daisy, OVERWORLD, 50.0, 64.0, 5.0))
        assertEquals(listOf("spawn"), regions.regions(daisy).names)
    }

    @Test
    fun `a crossing that already happened cannot be refused, and the handler that tries is reported`() {
        regions.events.listen<RegionEntered> { it.isCancelled = true }
        regions.join(daisy, OVERWORLD, 5.0, 64.0, 5.0)
        assertEquals(listOf("spawn"), regions.regions(daisy).names)
        assertTrue(regions.failures.single() is IllegalStateException)
    }

    @Test
    fun `a handler that throws is reported and the others still run`() {
        regions.events.listen<RegionEntered> { error("boom") }
        regions.join(daisy, OVERWORLD, 5.0, 64.0, 5.0)
        assertEquals(listOf("RegionEntered spawn JOIN"), seen)
        assertEquals("boom", regions.failures.single().message)
    }

    @Test
    fun `observers see only crossings that happened`() {
        val observed = CopyOnWriteArrayList<String>()
        regions.events.observe<RegionEntered> { observed += it.region.name }
        regions.events.listen<RegionEntered> { if (it.region == fountain) it.isCancelled = true }
        regions.join(daisy, OVERWORLD, 50.0, 64.0, 0.0)
        regions.move(daisy, OVERWORLD, 0.5, 64.0, 0.5)
        regions.move(daisy, OVERWORLD, 8.0, 64.0, 8.0)
        assertEquals(listOf("spawn"), observed)
    }

    @Test
    fun `quitting leaves every region and forgets the player`() {
        regions.join(daisy, OVERWORLD, 0.5, 64.0, 0.5)
        seen.clear()
        regions.quit(daisy)
        assertEquals(listOf("RegionLeft fountain QUIT", "RegionLeft spawn QUIT"), seen)
        assertTrue(regions.regions(daisy).isEmpty())
    }

    @Test
    fun `a region added around a player standing still is entered, and removing it is left`() {
        regions.join(daisy, OVERWORLD, 300.0, 64.0, 300.0)
        val shop = Region("shop", Cylinder(OVERWORLD, 300, 300, 4.0, 60, 70))
        regions.index.put(shop)
        regions.index.remove("shop")
        assertEquals(listOf("RegionEntered shop REGIONS_CHANGED", "RegionLeft shop REGIONS_CHANGED"), seen)
    }

    @Test
    fun `a region changed in another world leaves the players here alone`() {
        regions.join(daisy, OVERWORLD, 5.0, 64.0, 5.0)
        seen.clear()
        regions.index.put(Region("nether-hub", Cuboid.between(NETHER, 0, 0, 0, 10, 10, 10)))
        assertTrue(seen.isEmpty())
    }

    @Test
    fun `players are followed apart from one another`() {
        val rose = player("Rose")
        regions.join(daisy, OVERWORLD, 5.0, 64.0, 5.0)
        regions.join(rose, OVERWORLD, 50.0, 64.0, 5.0)
        assertEquals(listOf("spawn"), regions.regions(daisy).names)
        assertTrue(regions.regions(rose).isEmpty())
    }

    @Test
    fun `only region crossings can be listened to`() {
        assertThrows<IllegalArgumentException> { regions.events.listen<PlayerJoinEvent> { } }
        regions.events.listen<Any> { }
    }

    @Test
    fun `closing a handle stops its handler`() {
        val handle = regions.events.listen<RegionLeft> { seen += "extra" }
        handle.close()
        regions.join(daisy, OVERWORLD, 5.0, 64.0, 5.0)
        regions.move(daisy, OVERWORLD, 50.0, 64.0, 5.0)
        assertFalse("extra" in seen)
    }
}
