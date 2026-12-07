package studio.sculk.packet

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.execution.WorldKey
import studio.sculk.packet.spi.WaypointWire
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakePackets
import studio.sculk.testkit.FakeRuntime
import java.util.UUID

class WaypointTest {
    private val runtime = FakeRuntime().apply { start() }
    private val packets = FakePackets(runtime)
    private val steve = FakeEntity("Player Steve")

    @AfterEach
    fun close() = runtime.close()

    @Test
    fun `a waypoint is encoded as the protocol lays it out`() {
        val id = UUID(0x0102030405060708L, 0x090A0B0C0D0E0F10L)
        val bytes = WaypointWire.encode(TrackedWaypoint(TrackedWaypoint.Action.UPDATE, id, "a:b", 0x123456, BlockPosition(1, -1, 300)))
        val expected = byteArrayOf(2, 1) +
            (1..16).map { it.toByte() } +
            byteArrayOf(3, 'a'.code.toByte(), ':'.code.toByte(), 'b'.code.toByte()) +
            byteArrayOf(1, 0, 0x12, 0x34, 0x56) +
            byteArrayOf(1, 1) +
            byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x0F) +
            byteArrayOf(0xAC.toByte(), 0x02)
        assertArrayEquals(expected, bytes)
    }

    @Test
    fun `a waypoint without a colour or position sends neither`() {
        val bytes = WaypointWire.encode(TrackedWaypoint(TrackedWaypoint.Action.UNTRACK, UUID(0, 0), "a:b"))
        assertEquals(listOf<Byte>(1, 1), bytes.take(2))
        assertEquals(listOf<Byte>(0, 0), bytes.takeLast(2))
        assertEquals(2 + 16 + 4 + 1 + 1, bytes.size)
    }

    @Test
    fun `a waypoint refuses a malformed style or colour`() {
        assertThrows<IllegalArgumentException> { TrackedWaypoint(TrackedWaypoint.Action.TRACK, UUID(0, 0), "no namespace") }
        assertThrows<IllegalArgumentException> { TrackedWaypoint(TrackedWaypoint.Action.TRACK, UUID(0, 0), color = 0x1000000) }
    }

    @Test
    fun `a waypoint is sent like any clientbound packet and is never offered to handlers`() {
        packets.join(steve, WorldKey("minecraft:overworld"))
        val packet = TrackedWaypoint(TrackedWaypoint.Action.TRACK, UUID(1, 2), position = BlockPosition(0, 64, 0))
        assertTrue(packets.canSend(PacketType.TRACKED_WAYPOINT))
        packets.send(steve.id, packet)
        assertEquals(listOf(packet), packets.received(steve.id))
        assertFalse(PacketType.TRACKED_WAYPOINT in PacketType.ALL)
    }

    @Test
    fun `only clientbound types can be sent`() {
        assertFalse(packets.canSend(PacketType.CHAT_COMMAND))
        assertTrue(packets.canSend(PacketType.TELEPORT_ENTITY))
    }
}
