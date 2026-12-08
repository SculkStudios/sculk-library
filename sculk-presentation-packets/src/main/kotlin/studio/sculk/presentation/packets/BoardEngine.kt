package studio.sculk.presentation.packets

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.Style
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
import studio.sculk.presentation.NametagText
import studio.sculk.presentation.PerViewer
import studio.sculk.presentation.SidebarRow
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

    /** A server with no scoreboards of its own, for boards built without one. */
    data object None : BoardServer {
        override fun seesMainBoard(viewer: UUID): Boolean = true

        override fun inTeam(entry: String): Boolean = false

        override fun belowNameTaken(): Boolean = false

        override fun mainSidebar(): String? = null
    }
}

/**
 * Every packet-drawn sidebar, nametag and below-name line of one `PacketBoards`. Names carry [id],
 * unique per instance, so they never meet another plugin's or another instance's. Each board
 * remembers what each viewer's client holds, so every viewer may see their own text and is sent only
 * what changed for them. Thread-safe: one lock orders every change and its packets, so each client
 * receives creates before updates.
 */
internal class BoardEngine(private val packets: Packets, private val server: BoardServer, id: String) {
    private val lock = Any()
    private val sidebarName = "sk${id}s"
    private val belowName = "sk${id}b"
    private val teamPrefix = "sk${id}t"
    private var teams = 0

    // Viewers that were sent the shared state; changes go only to them, and a joining viewer gets a replay first.
    private val synced = LinkedHashSet<UUID>()
    private val boards = LinkedHashSet<Board>()
    private var belowCreated = false
    private var closed = false

    fun joined(viewer: UUID) {
        val redraws = ArrayList<() -> Unit>()
        synchronized(lock) {
            if (closed || !synced.add(viewer)) return
            if (belowCreated) belowObjective().forEach { send(viewer, it) }
            boards.forEach { board -> board.joined(viewer)?.let(redraws::add) }
        }
        // Outside the lock: a redraw may run inline and draw through this engine again.
        redraws.forEach { it() }
    }

    // The client forgets everything when it disconnects.
    fun left(viewer: UUID) {
        synchronized(lock) {
            synced.remove(viewer)
            boards.forEach { it.left(viewer) }
        }
    }

    fun open(viewer: UUID, entry: String, redraw: () -> Unit = {}): HudBoard = Board(viewer, entry, redraw)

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

    private class Sidebar(val title: Component, val rows: List<SidebarRow>, val format: ScoreFormat)

    private inner class Board(private val viewer: UUID, private val entry: String, private val redraw: () -> Unit) : HudBoard {
        private var sidebar: Sidebar? = null
        private var closed = false

        // The team, the text for everyone, and what each viewer's client holds.
        private var team: String? = null
        private var nametag: NametagText? = null
        private val nametagSent = HashMap<UUID, NametagText>()
        private var below: Component? = null
        private val belowSent = HashMap<UUID, Component>()

        // Whether the last render gave viewers their own text, which a joining viewer needs a render for.
        private var nametagPerViewer = false
        private var belowPerViewer = false

        private val active: Boolean get() = !closed && !this@BoardEngine.closed

        val showsBelow: Boolean get() = below != null

        /** Sends [joiner] the shared text at once; the redraw to run when the HUD renders per viewer. */
        fun joined(joiner: UUID): (() -> Unit)? {
            val tag = nametag
            val name = team
            if (tag != null && name != null) {
                send(joiner, ScoreboardTeam(name, ScoreboardTeam.Action.CREATE, tag.prefix, tag.suffix, listOf(entry)))
                nametagSent[joiner] = tag
            }
            below?.let {
                send(joiner, belowScore(entry, it))
                belowSent[joiner] = it
            }
            return redraw.takeIf { (nametagPerViewer && tag != null) || (belowPerViewer && below != null) }
        }

        fun left(leaver: UUID) {
            nametagSent.remove(leaver)
            belowSent.remove(leaver)
        }

        override fun sidebar(title: Component, rows: List<SidebarRow>, numberStyle: Style?): Boolean = synchronized(lock) {
            if (!active) return true
            if (!server.seesMainBoard(viewer)) {
                // The other board's display took the slot; only the objective is left to remove.
                removeSidebar(restore = false)
                return false
            }
            boards += this
            val shown = sidebar
            val format = numberStyle?.let(ScoreFormat::Styled) ?: ScoreFormat.Blank
            if (shown == null) {
                send(viewer, ScoreboardObjective(sidebarName, ScoreboardObjective.Action.CREATE, title, format))
                send(viewer, DisplayObjective(ScoreboardSlot.SIDEBAR, sidebarName))
            } else if (shown.title != title || shown.format != format) {
                send(viewer, ScoreboardObjective(sidebarName, ScoreboardObjective.Action.UPDATE, title, format))
            }
            val before = shown?.rows.orEmpty()
            rows.forEachIndexed { index, row ->
                // Scores count down from the line count, so a change of count moves every line.
                if (before.size != rows.size || before[index] != row) {
                    val number = row.number?.let(ScoreFormat::Fixed)
                    send(viewer, ScoreboardScore(line(index), sidebarName, rows.size - index, row.text, number))
                }
            }
            for (index in rows.size until before.size) send(viewer, ResetScore(line(index), sidebarName))
            sidebar = Sidebar(title, rows.toList(), format)
            return true
        }

        override fun nametag(text: NametagText, perViewer: PerViewer<NametagText>?): Boolean = synchronized(lock) {
            if (!active) return true
            // A client keeps an entry in one team; taking it from the server's team breaks that team's later removals.
            if (server.inTeam(entry)) {
                removeNametag()
                return false
            }
            boards += this
            val name = team ?: (teamPrefix + (++teams).toString(Character.MAX_RADIX)).also { team = it }
            nametag = text
            var own = false
            for (each in synced) {
                val wanted = perViewer?.forViewer(each)?.also { own = true } ?: text
                when (nametagSent[each]) {
                    null -> send(each, ScoreboardTeam(name, ScoreboardTeam.Action.CREATE, wanted.prefix, wanted.suffix, listOf(entry)))
                    wanted -> continue
                    else -> send(each, ScoreboardTeam(name, ScoreboardTeam.Action.UPDATE, wanted.prefix, wanted.suffix))
                }
                nametagSent[each] = wanted
            }
            nametagPerViewer = own
            return true
        }

        override fun belowName(text: Component, perViewer: PerViewer<Component>?): Boolean = synchronized(lock) {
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
            below = text
            var own = false
            for (each in synced) {
                val wanted = perViewer?.forViewer(each)?.also { own = true } ?: text
                if (belowSent[each] == wanted) continue
                send(each, belowScore(entry, wanted))
                belowSent[each] = wanted
            }
            belowPerViewer = own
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
            val name = team ?: return
            team = null
            nametag = null
            nametagSent.keys.forEach { send(it, ScoreboardTeam(name, ScoreboardTeam.Action.REMOVE)) }
            nametagSent.clear()
        }

        private fun removeBelow() {
            below ?: return
            below = null
            belowSent.keys.forEach { send(it, ResetScore(entry, belowName)) }
            belowSent.clear()
            if (boards.none { it !== this && it.showsBelow }) {
                belowCreated = false
                broadcast(ScoreboardObjective(belowName, ScoreboardObjective.Action.REMOVE))
            }
        }
    }
}
