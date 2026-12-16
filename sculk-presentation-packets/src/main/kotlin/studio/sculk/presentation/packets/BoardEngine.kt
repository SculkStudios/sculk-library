@file:OptIn(SculkInternal::class)

package studio.sculk.presentation.packets

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.Style
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import studio.sculk.packet.ClientboundPacket
import studio.sculk.packet.DisplayObjective
import studio.sculk.packet.Packets
import studio.sculk.packet.ResetScore
import studio.sculk.packet.ScoreFormat
import studio.sculk.packet.ScoreboardObjective
import studio.sculk.packet.ScoreboardScore
import studio.sculk.packet.ScoreboardSlot
import studio.sculk.packet.ScoreboardTeam
import studio.sculk.presentation.NametagText
import studio.sculk.presentation.PerViewer
import studio.sculk.presentation.SidebarRow
import studio.sculk.presentation.Surface
import studio.sculk.presentation.ViewerBoard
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
 * what changed for them; what could not be sent is not held, so the next draw sends it. Thread-safe:
 * one lock orders every change and its packets, so each client receives creates before updates. Nothing
 * of a plugin runs under it: text for one viewer is rendered first.
 */
internal class BoardEngine(private val packets: Packets, private val server: BoardServer, id: String) {
    private val lock = Any()
    private val sidebarName = "sk${id}s"
    private val belowName = "sk${id}b"
    private val teamPrefix = "sk${id}t"
    private var teams = 0

    // Viewers that were sent the shared state; changes go only to them, and a joining viewer gets a replay first. Each
    // has a token of their session: after a reconnect the same id is a client that holds nothing, with new relations.
    private val synced = LinkedHashMap<UUID, Any>()
    private val boards = LinkedHashSet<Board>()
    private var closed = false

    // Whose client has the below-name objective, and whether it also holds the slot there.
    private val belowHeld = HashMap<UUID, Boolean>()

    fun joined(viewer: UUID) {
        val asking = ArrayList<(UUID) -> Unit>()
        synchronized(lock) {
            if (closed || synced.putIfAbsent(viewer, Any()) != null) return
            boards.forEach { board -> board.joined(viewer)?.let(asking::add) }
        }
        // Outside the lock: a HUD may render inline and draw through this engine again.
        asking.forEach { it(viewer) }
    }

    // The client forgets everything when it disconnects.
    fun left(viewer: UUID) {
        synchronized(lock) {
            synced.remove(viewer)
            belowHeld.remove(viewer)
            boards.forEach { it.left(viewer) }
        }
    }

    /** The board of [viewer], named [entry]; [appeared] is given each viewer who joins and needs their own text of a name shown. */
    fun open(viewer: UUID, entry: String, appeared: (UUID) -> Unit = {}): ViewerBoard = Board(viewer, entry, appeared)

    fun close() {
        synchronized(lock) {
            boards.toList().forEach { it.close() }
            closed = true
            synced.clear()
        }
    }

    /** Whether [packet] went to [viewer]; not when they have just left, and their client is gone with everything it was sent. */
    private fun send(viewer: UUID, packet: ClientboundPacket): Boolean = packets.send(viewer, packet) is SculkResult.Success

    /** Gives [viewer]'s client what it still lacks of the below-name objective; false when that could not be sent. */
    private fun holdBelow(viewer: UUID): Boolean {
        if (viewer !in belowHeld) {
            if (!send(viewer, ScoreboardObjective(belowName, ScoreboardObjective.Action.CREATE))) return false
            belowHeld[viewer] = false
        }
        if (belowHeld[viewer] == false) {
            if (!send(viewer, DisplayObjective(ScoreboardSlot.BELOW_NAME, belowName))) return false
            belowHeld[viewer] = true
        }
        return true
    }

    // The client draws a below-name score as its number format followed by the objective's title, which is empty.
    private fun belowScore(entry: String, text: Component) = ScoreboardScore(entry, belowName, 0, format = ScoreFormat.Fixed(text))

    /** What a client holds, or with [whole] false only part of it, and nobody knows which. */
    private class Sidebar(val title: Component, val rows: List<SidebarRow>, val format: ScoreFormat, val whole: Boolean)

    private inner class Board(private val viewer: UUID, private val entry: String, private val appeared: (UUID) -> Unit) : ViewerBoard {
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

        /** Sends [joiner] the shared text at once; whom to ask for their own when the HUD renders per viewer. */
        fun joined(joiner: UUID): ((UUID) -> Unit)? {
            val tag = nametag
            val name = team
            if (tag != null && name != null) sendNametag(joiner, name, tag)
            below?.let { sendBelow(joiner, it) }
            return appeared.takeIf { (nametagPerViewer && tag != null) || (belowPerViewer && below != null) }
        }

        private fun sendNametag(to: UUID, name: String, text: NametagText) {
            val packet = when (nametagSent[to]) {
                null -> ScoreboardTeam(name, ScoreboardTeam.Action.CREATE, text.prefix, text.suffix, listOf(entry))
                text -> return
                else -> ScoreboardTeam(name, ScoreboardTeam.Action.UPDATE, text.prefix, text.suffix)
            }
            // Only once it was sent: a client that never got the create must not be sent an update.
            if (send(to, packet)) nametagSent[to] = text
        }

        private fun sendBelow(to: UUID, text: Component) {
            if (belowSent[to] != text && holdBelow(to) && send(to, belowScore(entry, text))) belowSent[to] = text
        }

        /**
         * Runs [draw] under the lock with the text [perViewer] gives each viewer who has their own, or [remove] and
         * false when the server [holds] the surface. It is rendered outside the lock, since that runs a plugin's
         * placeholders, so a viewer who joined or reconnected meanwhile is rendered before [draw] runs.
         */
        private fun <T : Any> drawName(
            perViewer: PerViewer<T>?,
            holds: () -> Boolean,
            remove: () -> Unit,
            draw: (own: Map<UUID, T>) -> Unit,
        ): Boolean {
            val own = HashMap<UUID, T>()
            val rendered = HashMap<UUID, Any>()
            while (true) {
                val missing = synchronized(lock) {
                    if (!active) return true
                    if (holds()) {
                        remove()
                        return false
                    }
                    val missing = if (perViewer == null) emptyMap() else synced.filter { (each, session) -> rendered[each] !== session }
                    if (missing.isEmpty()) {
                        boards += this
                        draw(own)
                        return true
                    }
                    missing
                }
                for ((each, session) in missing) {
                    rendered[each] = session
                    own.remove(each)
                    perViewer?.forViewer(each)?.let { own[each] = it }
                }
            }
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
            val create = ScoreboardObjective(sidebarName, ScoreboardObjective.Action.CREATE, title, format)
            if (shown == null && !send(viewer, create)) return true
            // Every part is sent again after a draw of which some did not arrive: each only sets what the client may have.
            val all = shown?.whole == false
            var whole = true
            fun show(packet: ClientboundPacket) {
                if (!send(viewer, packet)) whole = false
            }
            if (shown != null && (all || shown.title != title || shown.format != format)) {
                show(ScoreboardObjective(sidebarName, ScoreboardObjective.Action.UPDATE, title, format))
            }
            if (shown == null || all) show(DisplayObjective(ScoreboardSlot.SIDEBAR, sidebarName))
            val before = shown?.rows.orEmpty()
            rows.forEachIndexed { index, row ->
                // Scores count down from the line count, so a change of count moves every line.
                if (all || before.size != rows.size || before[index] != row) {
                    val number = row.number?.let(ScoreFormat::Fixed)
                    show(ScoreboardScore(line(index), sidebarName, rows.size - index, row.text, number))
                }
            }
            for (index in rows.size until if (all) Surface.Sidebar.MAX_LINES else before.size) show(ResetScore(line(index), sidebarName))
            sidebar = Sidebar(title, rows.toList(), format, whole)
            return true
        }

        // A client keeps an entry in one team; taking it from the server's team breaks that team's later removals.
        override fun nametag(text: NametagText, perViewer: PerViewer<NametagText>?): Boolean =
            drawName(perViewer, holds = { server.inTeam(entry) }, remove = ::removeNametag) { own ->
                val name = team ?: (teamPrefix + (++teams).toString(Character.MAX_RADIX)).also { team = it }
                nametag = text
                nametagPerViewer = own.isNotEmpty()
                for (each in synced.keys) sendNametag(each, name, own[each] ?: text)
            }

        override fun belowName(text: Component, perViewer: PerViewer<Component>?): Boolean =
            drawName(perViewer, holds = server::belowNameTaken, remove = ::removeBelow) { own ->
                below = text
                belowPerViewer = own.isNotEmpty()
                for (each in synced.keys) sendBelow(each, own[each] ?: text)
            }

        override fun nametagFor(viewer: UUID, text: NametagText): Boolean = synchronized(lock) {
            val name = team
            if (!active || name == null) return true
            if (server.inTeam(entry)) {
                removeNametag()
                return false
            }
            if (viewer in synced) sendNametag(viewer, name, text)
            return true
        }

        override fun belowNameFor(viewer: UUID, text: Component): Boolean = synchronized(lock) {
            if (!active || below == null) return true
            if (server.belowNameTaken()) {
                removeBelow()
                return false
            }
            if (viewer in synced) sendBelow(viewer, text)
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
                belowHeld.keys.forEach { send(it, ScoreboardObjective(belowName, ScoreboardObjective.Action.REMOVE)) }
                belowHeld.clear()
            }
        }
    }
}
