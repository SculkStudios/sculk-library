package studio.sculk.presentation.packets

import net.kyori.adventure.text.Component
import studio.sculk.packet.ClientboundPacket
import studio.sculk.packet.DisplayObjective
import studio.sculk.packet.Packets
import studio.sculk.packet.ResetScore
import studio.sculk.packet.ScoreFormat
import studio.sculk.packet.ScoreboardObjective
import studio.sculk.packet.ScoreboardScore
import studio.sculk.packet.ScoreboardSlot
import studio.sculk.packet.ScoreboardTeam
import studio.sculk.presentation.HudBoard
import java.util.UUID

/** What the server's own scoreboards hold, read only; the Paper implementation reads the main board. */
internal interface BoardServer {
    /** Whether [viewer] sees the main board, not a board another plugin gave them. */
    fun seesMainBoard(viewer: UUID): Boolean

    /** Whether [entry] is in a team on the main board. */
    fun inTeam(entry: String): Boolean

    /** Whether an objective on the main board holds the below-name slot. */
    fun belowNameTaken(): Boolean

    /** The main board's sidebar objective, shown again when a packet sidebar goes. */
    fun mainSidebar(): String?
}

/**
 * Every packet-drawn sidebar, nametag and below-name line of one `PacketBoards`. Names carry [id],
 * unique per instance, so they never meet another plugin's or another instance's. Thread-safe: one
 * lock orders every change and its packets, so each client receives creates before updates.
 */
internal class BoardEngine(private val packets: Packets, private val server: BoardServer, id: String) {
    private val lock = Any()
    private val sidebarName = "sk${id}s"
    private val belowName = "sk${id}b"
    private val teamPrefix = "sk${id}t"
    private var teams = 0

    // Viewers that hold every shared create; broadcasts go only to them, and a joining viewer gets a replay first.
    private val synced = HashSet<UUID>()
    private val boards = LinkedHashSet<Board>()
    private var belowCreated = false
    private var closed = false

    fun joined(viewer: UUID) {
        synchronized(lock) {
            if (closed || !synced.add(viewer)) return
            if (belowCreated) belowObjective().forEach { send(viewer, it) }
            boards.forEach { board ->
                board.nametag?.let { send(viewer, it.create(board.entry)) }
                board.below?.let { send(viewer, belowScore(board.entry, it)) }
            }
        }
    }

    // The client forgets everything when it disconnects.
    fun left(viewer: UUID) {
        synchronized(lock) { synced.remove(viewer) }
    }

    fun open(viewer: UUID, entry: String): HudBoard = Board(viewer, entry)

    fun close() {
        synchronized(lock) {
            boards.toList().forEach { it.close() }
            closed = true
            synced.clear()
        }
    }

    private fun send(viewer: UUID, packet: ClientboundPacket) {
        // A viewer who has just left fails here; their client is gone with everything it was sent.
        packets.send(viewer, packet)
    }

    private fun broadcast(packet: ClientboundPacket) {
        synced.forEach { send(it, packet) }
    }

    private fun belowObjective() = listOf(
        ScoreboardObjective(belowName, ScoreboardObjective.Action.CREATE),
        DisplayObjective(ScoreboardSlot.BELOW_NAME, belowName),
    )

    // The client draws a below-name score as its number format followed by the objective's title, which is empty.
    private fun belowScore(entry: String, text: Component) = ScoreboardScore(entry, belowName, 0, format = ScoreFormat.Fixed(text))

    private class Nametag(val team: String, val prefix: Component, val suffix: Component) {
        fun create(entry: String) = ScoreboardTeam(team, ScoreboardTeam.Action.CREATE, prefix, suffix, listOf(entry))
    }

    private class Sidebar(val title: Component, val lines: List<Component>)

    private inner class Board(private val viewer: UUID, val entry: String) : HudBoard {
        var nametag: Nametag? = null
        var below: Component? = null
        private var sidebar: Sidebar? = null
        private var closed = false

        private val active: Boolean get() = !closed && !this@BoardEngine.closed

        override fun sidebar(title: Component, lines: List<Component>): Boolean = synchronized(lock) {
            if (!active) return true
            if (!server.seesMainBoard(viewer)) {
                // The other board's display took the slot; only the objective is left to remove.
                removeSidebar(restore = false)
                return false
            }
            boards += this
            val shown = sidebar
            if (shown == null) {
                send(viewer, ScoreboardObjective(sidebarName, ScoreboardObjective.Action.CREATE, title, ScoreFormat.Blank))
                send(viewer, DisplayObjective(ScoreboardSlot.SIDEBAR, sidebarName))
            } else if (shown.title != title) {
                send(viewer, ScoreboardObjective(sidebarName, ScoreboardObjective.Action.UPDATE, title, ScoreFormat.Blank))
            }
            val before = shown?.lines.orEmpty()
            lines.forEachIndexed { index, line ->
                // Scores count down from the line count, so a change of count moves every line.
                if (before.size != lines.size || before[index] != line) {
                    send(viewer, ScoreboardScore(line(index), sidebarName, lines.size - index, line))
                }
            }
            for (index in lines.size until before.size) send(viewer, ResetScore(line(index), sidebarName))
            sidebar = Sidebar(title, lines.toList())
            return true
        }

        override fun nametag(prefix: Component, suffix: Component): Boolean = synchronized(lock) {
            if (!active) return true
            // A client keeps an entry in one team; taking it from the server's team breaks that team's later removals.
            if (server.inTeam(entry)) {
                removeNametag()
                return false
            }
            boards += this
            val shown = nametag
            if (shown == null) {
                val created = Nametag(teamPrefix + (++teams).toString(Character.MAX_RADIX), prefix, suffix)
                nametag = created
                broadcast(created.create(entry))
            } else if (shown.prefix != prefix || shown.suffix != suffix) {
                nametag = Nametag(shown.team, prefix, suffix)
                broadcast(ScoreboardTeam(shown.team, ScoreboardTeam.Action.UPDATE, prefix, suffix))
            }
            return true
        }

        override fun belowName(text: Component): Boolean = synchronized(lock) {
            if (!active) return true
            if (server.belowNameTaken()) {
                removeBelow()
                return false
            }
            boards += this
            if (!belowCreated) {
                belowCreated = true
                belowObjective().forEach(::broadcast)
            }
            if (below != text) {
                below = text
                broadcast(belowScore(entry, text))
            }
            return true
        }

        override fun hideSidebar() {
            synchronized(lock) { if (active) removeSidebar(restore = server.seesMainBoard(viewer)) }
        }

        override fun hideNametag() {
            synchronized(lock) { if (active) removeNametag() }
        }

        override fun hideBelowName() {
            synchronized(lock) { if (active) removeBelow() }
        }

        override fun close() {
            synchronized(lock) {
                if (closed) return
                removeSidebar(restore = !this@BoardEngine.closed && server.seesMainBoard(viewer))
                removeNametag()
                removeBelow()
                closed = true
                boards -= this
            }
        }

        private fun line(index: Int) = "$sidebarName.$index"

        private fun removeSidebar(restore: Boolean) {
            sidebar ?: return
            sidebar = null
            send(viewer, ScoreboardObjective(sidebarName, ScoreboardObjective.Action.REMOVE))
            // Removing the objective empties the slot; the main board's own sidebar shows in it again.
            if (restore) server.mainSidebar()?.let { send(viewer, DisplayObjective(ScoreboardSlot.SIDEBAR, it)) }
        }

        private fun removeNametag() {
            val shown = nametag ?: return
            nametag = null
            broadcast(ScoreboardTeam(shown.team, ScoreboardTeam.Action.REMOVE))
        }

        private fun removeBelow() {
            below ?: return
            below = null
            broadcast(ResetScore(entry, belowName))
            if (boards.none { it !== this && it.below != null }) {
                belowCreated = false
                broadcast(ScoreboardObjective(belowName, ScoreboardObjective.Action.REMOVE))
            }
        }
    }
}
