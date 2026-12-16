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
import studio.sculk.presentation.BoardViewer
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
 * unique per instance, so they never meet another plugin's or another instance's. What each viewer's
 * client holds is recorded packet by packet as it was sent, so every viewer may see their own text and
 * is sent only what changed for them, and the next draw sends what did not get through. Thread-safe:
 * one lock orders every change and its packets, so each client receives creates before updates. Nothing
 * of a plugin runs under it: text for one viewer is rendered first.
 */
internal class BoardEngine(private val packets: Packets, private val server: BoardServer, id: String) {
    private val lock = Any()
    private val sidebarName = "sk${id}s"
    private val belowName = "sk${id}b"
    private val teamPrefix = "sk${id}t"
    private var teams = 0

    // Changes go only to these, and a joining viewer gets a replay of the shared state first.
    private val clients = LinkedHashMap<UUID, Client>()
    private val boards = LinkedHashSet<Board>()
    private var closed = false

    fun joined(viewer: UUID) {
        val client = Client(viewer)
        val asking = ArrayList<(BoardViewer) -> Unit>()
        synchronized(lock) {
            if (closed || clients.putIfAbsent(viewer, client) != null) return
            boards.toList().forEach { board -> board.joined(client)?.let(asking::add) }
        }
        // Outside the lock: a HUD may render inline and draw through this engine again.
        asking.forEach { it(client) }
    }

    // The client forgets everything when it disconnects.
    fun left(viewer: UUID) {
        synchronized(lock) {
            clients.remove(viewer)
            boards.forEach { it.left(viewer) }
        }
    }

    /** The board of [viewer], named [entry]; [appeared] is given each viewer who joins and needs their own text of a name shown. */
    fun open(viewer: UUID, entry: String, appeared: (BoardViewer) -> Unit = {}): ViewerBoard = Board(viewer, entry, appeared)

    fun close() {
        synchronized(lock) {
            boards.toList().forEach { it.close() }
            closed = true
            clients.clear()
        }
    }

    private fun send(viewer: UUID, packet: ClientboundPacket): Boolean = packets.send(viewer, packet) is SculkResult.Success

    /** Whether [packet] went to [client]; never once it left, also when the same player is back with another. */
    private fun send(client: Client, packet: ClientboundPacket): Boolean = clients[client.id] === client && send(client.id, packet)

    /** Gives [client] what it still lacks of the below-name objective; false when that could not be sent. */
    private fun holdBelow(client: Client): Boolean {
        if (!client.belowCreated) {
            if (!send(client, ScoreboardObjective(belowName, ScoreboardObjective.Action.CREATE))) return false
            client.belowCreated = true
        }
        if (!client.belowPlaced) {
            if (!send(client, DisplayObjective(ScoreboardSlot.BELOW_NAME, belowName))) return false
            client.belowPlaced = true
        }
        return true
    }

    /** Whether the server holds the below-name slot: then every client shows the server's line there until a draw takes it back. */
    private fun belowTaken(): Boolean {
        if (!server.belowNameTaken()) return false
        clients.values.forEach { it.belowPlaced = false }
        return true
    }

    // The client draws a below-name score as its number format followed by the objective's title, which is empty.
    private fun belowScore(entry: String, text: Component) = ScoreboardScore(entry, belowName, 0, format = ScoreFormat.Fixed(text))

    /** One client from join until it leaves, and the names it holds; a player who comes back has another, which holds nothing. */
    private class Client(override val id: UUID) : BoardViewer {
        val nametags = HashMap<Board, NametagText>()
        val belows = HashMap<Board, Component>()

        /** Whether the client has the below-name objective, and whether that holds the slot there. */
        var belowCreated = false
        var belowPlaced = false
    }

    /** What the player's client holds of their sidebar; without a title, not even its objective. */
    private class Sidebar {
        var title: Component? = null
        var format: ScoreFormat? = null
        var placed = false
        val lines = HashMap<Int, ScoreboardScore>()
    }

    private inner class Board(private val viewer: UUID, private val entry: String, private val appeared: (BoardViewer) -> Unit) :
        ViewerBoard {
        private var sidebar: Sidebar? = null
        private var closed = false

        // The team, and the text for everyone.
        private var team: String? = null
        private var nametag: NametagText? = null
        private var below: Component? = null

        // Whether the last render gave viewers their own text, which a joining viewer needs a render for.
        private var nametagPerViewer = false
        private var belowPerViewer = false

        private val active: Boolean get() = !closed && !this@BoardEngine.closed

        val showsBelow: Boolean get() = below != null

        /** Sends [joiner] the shared text at once; whom to ask for their own when the HUD renders per viewer. */
        fun joined(joiner: Client): ((BoardViewer) -> Unit)? {
            val tag = nametag
            val name = team
            if (tag != null && name != null) sendNametag(joiner, name, tag)
            below?.let { sendBelow(joiner, it) }
            return appeared.takeIf { (nametagPerViewer && tag != null) || (belowPerViewer && below != null) }
        }

        private fun sendNametag(to: Client, name: String, text: NametagText) {
            val packet = when (to.nametags[this]) {
                null -> ScoreboardTeam(name, ScoreboardTeam.Action.CREATE, text.prefix, text.suffix, listOf(entry))
                text -> return
                else -> ScoreboardTeam(name, ScoreboardTeam.Action.UPDATE, text.prefix, text.suffix)
            }
            // Only once it was sent: a client that never got the create must not be sent an update.
            if (send(to, packet)) to.nametags[this] = text
        }

        private fun sendBelow(to: Client, text: Component) {
            // The slot first, also for a text the client has: the server may have had it since.
            if (holdBelow(to) && to.belows[this] != text && send(to, belowScore(entry, text))) to.belows[this] = text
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
            draw: (own: Map<Client, T?>) -> Unit,
        ): Boolean {
            val own = HashMap<Client, T?>()
            while (true) {
                val missing = synchronized(lock) {
                    if (!active) return true
                    if (holds()) {
                        remove()
                        return false
                    }
                    val missing = if (perViewer == null) emptyList() else clients.values.filter { it !in own }
                    if (missing.isEmpty()) {
                        boards += this
                        draw(own)
                        return true
                    }
                    missing
                }
                for (each in missing) own[each] = perViewer?.forViewer(each.id)
            }
        }

        /** Calls [draw] for each client there is, which may leave meanwhile: a packet backend may call back as it sends. */
        private fun <T : Any> forEachClient(own: Map<Client, T?>, text: T, draw: (Client, T) -> Unit) {
            for (each in clients.values.toList()) draw(each, own[each] ?: text)
        }

        fun left(leaver: UUID) {
            if (leaver == viewer) sidebar = null
        }

        override fun sidebar(title: Component, rows: List<SidebarRow>, numberStyle: Style?): Boolean = synchronized(lock) {
            if (!active) return true
            if (!server.seesMainBoard(viewer)) {
                // The other board's display took the slot; only the objective is left to remove.
                removeSidebar(restore = false)
                return false
            }
            boards += this
            val held = sidebar ?: Sidebar().also { sidebar = it }
            var whole = true
            fun show(packet: ClientboundPacket): Boolean {
                // Not to a client that replaced the one this is drawn for while a packet was sent.
                val sent = sidebar === held && send(viewer, packet)
                if (!sent) whole = false
                return sent
            }
            val format = numberStyle?.let(ScoreFormat::Styled) ?: ScoreFormat.Blank
            if (held.title != title || held.format != format) {
                val action = if (held.title == null) ScoreboardObjective.Action.CREATE else ScoreboardObjective.Action.UPDATE
                if (show(ScoreboardObjective(sidebarName, action, title, format))) {
                    held.title = title
                    held.format = format
                } else if (held.title == null) {
                    return false
                }
            }
            if (!held.placed && show(DisplayObjective(ScoreboardSlot.SIDEBAR, sidebarName))) held.placed = true
            rows.forEachIndexed { index, row ->
                // Scores count down from the line count, so a change of count moves every line.
                val score = ScoreboardScore(line(index), sidebarName, rows.size - index, row.text, row.number?.let(ScoreFormat::Fixed))
                if (held.lines[index] != score && show(score)) held.lines[index] = score
            }
            for (index in rows.size until Surface.Sidebar.MAX_LINES) {
                if (index in held.lines && show(ResetScore(line(index), sidebarName))) held.lines.remove(index)
            }
            return whole
        }

        // A client keeps an entry in one team; taking it from the server's team breaks that team's later removals.
        override fun nametag(text: NametagText, perViewer: PerViewer<NametagText>?): Boolean =
            drawName(perViewer, holds = { server.inTeam(entry) }, remove = ::removeNametag) { own ->
                val name = team ?: (teamPrefix + (++teams).toString(Character.MAX_RADIX)).also { team = it }
                nametag = text
                nametagPerViewer = own.values.any { it != null }
                forEachClient(own, text) { each, its -> sendNametag(each, name, its) }
            }

        override fun belowName(text: Component, perViewer: PerViewer<Component>?): Boolean =
            drawName(perViewer, holds = ::belowTaken, remove = ::removeBelow) { own ->
                below = text
                belowPerViewer = own.values.any { it != null }
                forEachClient(own, text, ::sendBelow)
            }

        override fun nametagFor(viewer: BoardViewer, text: NametagText): Boolean = synchronized(lock) {
            val name = team
            if (!active || name == null) return true
            if (server.inTeam(entry)) {
                removeNametag()
                return false
            }
            (viewer as? Client)?.let { sendNametag(it, name, text) }
            return true
        }

        override fun belowNameFor(viewer: BoardViewer, text: Component): Boolean = synchronized(lock) {
            if (!active || below == null) return true
            if (belowTaken()) {
                removeBelow()
                return false
            }
            (viewer as? Client)?.let { sendBelow(it, text) }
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
            val held = sidebar ?: return
            // Another board's display has the slot, also when the removal below does not get through.
            if (!restore) held.placed = false
            if (held.title != null && !send(viewer, ScoreboardObjective(sidebarName, ScoreboardObjective.Action.REMOVE))) return
            sidebar = null
            // Removing the objective empties the slot; the main board's own sidebar shows in it again.
            if (restore && held.title != null) server.mainSidebar()?.let { send(viewer, DisplayObjective(ScoreboardSlot.SIDEBAR, it)) }
        }

        private fun removeNametag() {
            val name = team ?: return
            team = null
            nametag = null
            for (each in clients.values.toList()) {
                if (each.nametags.remove(this) != null) send(each, ScoreboardTeam(name, ScoreboardTeam.Action.REMOVE))
            }
        }

        private fun removeBelow() {
            below ?: return
            below = null
            val last = boards.none { it !== this && it.showsBelow }
            for (each in clients.values.toList()) {
                if (each.belows.remove(this) != null) send(each, ResetScore(entry, belowName))
                if (last && each.belowCreated && send(each, ScoreboardObjective(belowName, ScoreboardObjective.Action.REMOVE))) {
                    each.belowCreated = false
                    each.belowPlaced = false
                }
            }
        }
    }
}
