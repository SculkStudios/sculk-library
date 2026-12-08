package studio.sculk.effect.packets

import org.bukkit.Location
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.effect.packets.WaypointRules.Step
import studio.sculk.testkit.FakePackets
import studio.sculk.testkit.FakeRuntime
import java.util.UUID

/** When a viewer's client is given a waypoint at a place, and when it is told to forget it. */
class WaypointRulesTest {
    private val overworld = UUID(0, 1)
    private val nether = UUID(0, 2)
    private val waypoint = Place(overworld, 0.0, 64.0, 0.0)
    private val near = Place(overworld, 30.0, 64.0, 40.0)
    private val far = Place(overworld, 300.0, 64.0, 0.0)
    private val runtime = FakeRuntime().apply { start() }

    @AfterEach
    fun close() = runtime.close()

    @Test
    fun `a viewer in range is sent the waypoint once and kept while they stay`() {
        assertEquals(Step.TRACK, WaypointRules.step(null, near, waypoint, range = 50.0))
        assertEquals(Step.STAY, WaypointRules.step(overworld, near, waypoint, range = 50.0))
    }

    @Test
    fun `range is a sphere around the waypoint and inclusive at its edge`() {
        assertTrue(WaypointRules.reaches(near, waypoint, range = 50.0))
        assertFalse(WaypointRules.reaches(near, waypoint, range = 49.9))
        assertFalse(WaypointRules.reaches(Place(nether, 0.0, 64.0, 0.0), waypoint, range = 1e9), "another world is never in range")
    }

    @Test
    fun `a viewer who walks away is told to forget it, and one out of range is left alone`() {
        assertEquals(Step.UNTRACK, WaypointRules.step(overworld, far, waypoint, range = 50.0))
        assertEquals(Step.STAY, WaypointRules.step(null, far, waypoint, range = 50.0))
    }

    @Test
    fun `a viewer back from another world is sent it again, as the client dropped it with the world`() {
        val back = Place(overworld, 0.0, 64.0, 0.0)
        assertEquals(Step.TRACK, WaypointRules.step(nether, back, waypoint, range = 50.0))
    }

    @Test
    fun `an offline viewer's copy is forgotten without a packet`() {
        assertEquals(Step.FORGET, WaypointRules.step(overworld, null, waypoint, range = 50.0))
        assertEquals(Step.STAY, WaypointRules.step(null, null, waypoint, range = 50.0))
    }

    @Test
    fun `a waypoint needs a world`() {
        val waypoints = PositionalWaypoints(FakePackets(runtime), runtime.scope)
        assertTrue(waypoints.isAvailable, "FakePackets models every clientbound packet")
        assertThrows<IllegalArgumentException> { waypoints.show(Location(null, 0.0, 0.0, 0.0)) }
        assertEquals(emptyList<PositionalWaypoint>(), waypoints.shown.toList())
    }
}
