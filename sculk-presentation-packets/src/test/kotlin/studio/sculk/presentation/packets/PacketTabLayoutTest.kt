package studio.sculk.presentation.packets

import net.kyori.adventure.text.Component
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.execution.WorldKey
import studio.sculk.packet.PlayerInfoAdd
import studio.sculk.packet.PlayerInfoRemove
import studio.sculk.packet.ProfileTextures
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakePackets
import studio.sculk.testkit.FakeRuntime

class PacketTabLayoutTest {
    private val runtime = FakeRuntime().apply { start() }
    private val packets = FakePackets(runtime)
    private val steve = FakeEntity("Player Steve")
    private val alex = FakeEntity("Player Alex")
    private val layout = PacketTabLayout(packets)

    init {
        listOf(steve, alex).forEach { packets.join(it, WorldKey("minecraft:overworld")) }
    }

    @AfterEach
    fun close() = runtime.close()

    private fun added(viewer: FakeEntity) = packets.received(viewer.id).filterIsInstance<PlayerInfoAdd>()

    @Test
    fun `a layout fills every slot with a listed entry ordered from the top of the first column`() {
        layout.show(steve.id, mapOf(PacketTabLayout.slot(1, 0) to TabSlot(Component.text("Online: 3"), latency = 40)))
        val entries = added(steve)
        assertEquals(PacketTabLayout.SLOTS, entries.size)
        assertTrue(entries.all { it.listed && it.name.length <= PlayerInfoAdd.MAX_NAME })
        assertEquals(entries.sortedBy { it.name }, entries, "older clients order entries by profile name")
        assertEquals(entries.sortedByDescending { it.listOrder }, entries, "newer clients order them by list order")
        val second = entries[PacketTabLayout.ROWS]
        assertEquals(Component.text("Online: 3"), second.displayName)
        assertEquals(40, second.latency)
        assertEquals(Component.empty(), entries[0].displayName)
        assertTrue(packets.received(alex.id).isEmpty(), "each viewer has their own layout")
    }

    @Test
    fun `a change sends only the slots that changed and a new skin replaces its entry`() {
        layout.show(steve.id, mapOf(0 to TabSlot(Component.text("A")), 1 to TabSlot(Component.text("B"))))
        packets.clearReceived(steve.id)
        val skin = ProfileTextures("dGV4dHVyZXM=")
        layout.show(steve.id, mapOf(0 to TabSlot(Component.text("A2")), 1 to TabSlot(Component.text("B"), skin)))
        val sent = packets.received(steve.id)
        assertEquals(3, sent.size)
        val renamed = sent[0] as PlayerInfoAdd
        assertEquals(Component.text("A2"), renamed.displayName)
        val removed = sent[1] as PlayerInfoRemove
        val reskinned = sent[2] as PlayerInfoAdd
        assertEquals(listOf(reskinned.uuid), removed.uuids)
        assertEquals(skin, reskinned.textures)
    }

    @Test
    fun `hiding removes every entry and a slot outside the layout is refused`() {
        layout.show(steve.id, emptyMap())
        val uuids = added(steve).map { it.uuid }
        packets.clearReceived(steve.id)
        layout.hide(steve.id)
        assertEquals(listOf(PlayerInfoRemove(uuids)), packets.received(steve.id))
        assertThrows<IllegalArgumentException> { layout.show(steve.id, mapOf(PacketTabLayout.SLOTS to TabSlot(Component.empty()))) }
        assertThrows<IllegalArgumentException> { PacketTabLayout.slot(4, 0) }
    }
}
