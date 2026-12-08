package studio.sculk.presentation.packets

import net.kyori.adventure.text.Component
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.execution.WorldKey
import studio.sculk.packet.ScoreboardObjective
import studio.sculk.packet.ScoreboardTeam
import studio.sculk.presentation.NametagText
import studio.sculk.presentation.SidebarRow
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakePackets
import studio.sculk.testkit.FakeRuntime

/** What a plugin's own test does: packet boards over `FakePackets`, with no server and no plugin. */
class PacketBoardsTest {
    private val runtime = FakeRuntime().apply { start() }
    private val packets = FakePackets(runtime)
    private val world = WorldKey("minecraft:overworld")
    private val steve = FakeEntity("Player Steve")
    private val alex = FakeEntity("Player Alex")
    private val scope = runtime.scope.resources.child("boards")
    private val boards = PacketBoards(packets, scope)

    @AfterEach
    fun close() = runtime.close()

    @Test
    fun `boards built without a server draw for the viewers reported to them and clean up when the scope closes`() {
        listOf(steve, alex).forEach {
            packets.join(it, world)
            boards.joined(it.id)
        }
        val board = boards.attach(steve.id, "Steve")
        board.sidebar(Component.text("Sculk"), listOf(SidebarRow(Component.text("Coins 10"))))
        board.nametag(NametagText(Component.text("[VIP] "), Component.empty()))

        val team = packets.received(alex.id).filterIsInstance<ScoreboardTeam>().single()
        assertEquals(listOf("Steve"), team.entries)
        assertTrue(packets.received(alex.id).none { it is ScoreboardObjective }, "only Steve gets his sidebar")
        assertEquals(2, packets.received(steve.id).count { it is ScoreboardObjective || it is ScoreboardTeam })

        packets.clearReceived(alex.id)
        scope.close()
        assertEquals(listOf(ScoreboardTeam(team.name, ScoreboardTeam.Action.REMOVE)), packets.received(alex.id))
    }
}
