@file:OptIn(SculkInternal::class)

package studio.sculk.presentation.packets

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.Style
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import studio.sculk.execution.WorldKey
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
import studio.sculk.testkit.FakeEntity
import studio.sculk.testkit.FakePackets
import studio.sculk.testkit.FakeRuntime
import java.util.UUID
import kotlin.concurrent.thread

/** The packet surfaces over the fake connection: what each client receives, and what it never does. */
class BoardEngineTest {
    private val runtime = FakeRuntime().apply { start() }
    private val packets = FakePackets(runtime)
    private val world = WorldKey("minecraft:overworld")
    private val steve = FakeEntity("Player Steve")
    private val alex = FakeEntity("Player Alex")
    private val server = MainBoardState()
    private val engine = BoardEngine(packets, server, "abc123")

    private class MainBoardState : BoardServer {
        var foreignBoard = false
        val teams = HashSet<String>()
        var belowNameTaken = false
        var sidebar: String? = null

        override fun seesMainBoard(viewer: UUID): Boolean = !foreignBoard

        override fun inTeam(entry: String): Boolean = entry in teams

        override fun belowNameTaken(): Boolean = belowNameTaken

        override fun mainSidebar(): String? = sidebar
    }

    init {
        listOf(steve, alex).forEach {
            packets.join(it, world)
            engine.joined(it.id)
        }
    }

    @AfterEach
    fun close() = runtime.close()

    private fun text(value: String): Component = Component.text(value)

    private fun received(viewer: UUID): List<ClientboundPacket> = packets.received(viewer).also { packets.clearReceived(viewer) }

    @Test
    fun `a sidebar is one objective without numbers and a redraw sends only the lines that changed`() {
        val board = engine.open(steve.id, "Steve")
        assertTrue(board.sidebar(text("Sculk"), rows("Coins 10", "Static")))
        assertEquals(
            listOf(
                ScoreboardObjective("skabc123s", ScoreboardObjective.Action.CREATE, text("Sculk"), ScoreFormat.Blank),
                DisplayObjective(ScoreboardSlot.SIDEBAR, "skabc123s"),
                ScoreboardScore("skabc123s.0", "skabc123s", 2, text("Coins 10")),
                ScoreboardScore("skabc123s.1", "skabc123s", 1, text("Static")),
            ),
            received(steve.id),
        )
        board.sidebar(text("Sculk"), rows("Coins 11", "Static"))
        assertEquals(listOf(ScoreboardScore("skabc123s.0", "skabc123s", 2, text("Coins 11"))), received(steve.id))
        board.sidebar(text("Sculk"), rows("Coins 11"))
        assertEquals(
            listOf(ScoreboardScore("skabc123s.0", "skabc123s", 1, text("Coins 11")), ResetScore("skabc123s.1", "skabc123s")),
            received(steve.id),
        )
        assertTrue(received(alex.id).isEmpty())
    }

    @Test
    fun `a sidebar's numbers are fixed text per line over the objective's style, and a change of style updates only the objective`() {
        val board = engine.open(steve.id, "Steve")
        val gold = Style.style(NamedTextColor.GOLD)
        board.sidebar(text("Sculk"), listOf(SidebarRow(text("Kills"), text("5")), SidebarRow(text("Rank"))), gold)
        assertEquals(
            listOf(
                ScoreboardObjective("skabc123s", ScoreboardObjective.Action.CREATE, text("Sculk"), ScoreFormat.Styled(gold)),
                DisplayObjective(ScoreboardSlot.SIDEBAR, "skabc123s"),
                ScoreboardScore("skabc123s.0", "skabc123s", 2, text("Kills"), ScoreFormat.Fixed(text("5"))),
                ScoreboardScore("skabc123s.1", "skabc123s", 1, text("Rank")),
            ),
            received(steve.id),
        )
        board.sidebar(text("Sculk"), listOf(SidebarRow(text("Kills"), text("5")), SidebarRow(text("Rank"))))
        assertEquals(
            listOf(ScoreboardObjective("skabc123s", ScoreboardObjective.Action.UPDATE, text("Sculk"), ScoreFormat.Blank)),
            received(steve.id),
        )
    }

    @Test
    fun `a sidebar that yields to another board removes its objective before it is ever created again`() {
        val board = engine.open(steve.id, "Steve")
        board.sidebar(text("Sculk"), rows("Line"))
        received(steve.id)
        server.foreignBoard = true
        assertFalse(board.sidebar(text("Sculk"), rows("Line")))
        assertEquals(listOf(ScoreboardObjective("skabc123s", ScoreboardObjective.Action.REMOVE)), received(steve.id))
        server.foreignBoard = false
        assertTrue(board.sidebar(text("Sculk"), rows("Line")))
        assertEquals(ScoreboardObjective.Action.CREATE, (received(steve.id).first() as ScoreboardObjective).action)
    }

    @Test
    fun `hiding the sidebar shows the main board's own sidebar again`() {
        server.sidebar = "kills"
        val board = engine.open(steve.id, "Steve")
        board.sidebar(text("Sculk"), rows("Line"))
        received(steve.id)
        board.hideSidebar()
        assertEquals(
            listOf(ScoreboardObjective("skabc123s", ScoreboardObjective.Action.REMOVE), DisplayObjective(ScoreboardSlot.SIDEBAR, "kills")),
            received(steve.id),
        )
    }

    @Test
    fun `a nametag reaches every viewer, and a viewer who joins later receives it on joining`() {
        val board = engine.open(steve.id, "Steve")
        assertTrue(board.nametag(NametagText(text("[VIP] "), text(" *"))))
        val created = ScoreboardTeam("skabc123t1", ScoreboardTeam.Action.CREATE, text("[VIP] "), text(" *"), listOf("Steve"))
        assertEquals(listOf(created), received(steve.id))
        assertEquals(listOf(created), received(alex.id))
        board.nametag(NametagText(text("[MVP] "), text(" *")))
        assertEquals(listOf(ScoreboardTeam("skabc123t1", ScoreboardTeam.Action.UPDATE, text("[MVP] "), text(" *"))), received(alex.id))

        val late = FakeEntity("Player Late")
        packets.join(late, world)
        engine.joined(late.id)
        engine.joined(late.id)
        assertEquals(listOf(created.copy(prefix = text("[MVP] "))), received(late.id))
    }

    @Test
    fun `a per-viewer nametag gives each client its own text and a late viewer asks the HUD to render for them`() {
        val relation = mutableMapOf(steve.id to "ally", alex.id to "enemy")
        val asked = mutableListOf<BoardViewer>()
        val board = engine.open(steve.id, "Steve") { asked += it }
        val perViewer = PerViewer { viewer -> relation[viewer]?.let { NametagText(text("[$it] "), text("")) } }
        board.nametag(NametagText(text("[?] "), text("")), perViewer)
        val created = ScoreboardTeam("skabc123t1", ScoreboardTeam.Action.CREATE, text("[ally] "), text(""), listOf("Steve"))
        assertEquals(listOf(created), received(steve.id))
        assertEquals("[enemy] ", plain((received(alex.id).single() as ScoreboardTeam).prefix))

        relation[alex.id] = "ally"
        board.nametag(NametagText(text("[?] "), text("")), perViewer)
        assertTrue(received(steve.id).isEmpty(), "Steve's text did not change, so nothing is sent to him")
        assertEquals(listOf(ScoreboardTeam("skabc123t1", ScoreboardTeam.Action.UPDATE, text("[ally] "), text(""))), received(alex.id))

        val late = FakeEntity("Player Late")
        packets.join(late, world)
        engine.joined(late.id)
        assertEquals("[?] ", plain((received(late.id).single() as ScoreboardTeam).prefix))
        assertEquals(listOf(late.id), asked.map { it.id })
        received(steve.id)
        received(alex.id)
        repeat(2) { board.nametagFor(asked.single(), NametagText(text("[enemy] "), text(""))) }
        assertEquals(listOf(ScoreboardTeam("skabc123t1", ScoreboardTeam.Action.UPDATE, text("[enemy] "), text(""))), received(late.id))
        assertTrue(received(steve.id).isEmpty() && received(alex.id).isEmpty(), "nobody else is sent anything")

        engine.left(late.id)
        board.nametagFor(asked.single(), NametagText(text("[ally] "), text("")))
        assertTrue(received(late.id).isEmpty(), "the viewer has left")
    }

    @Test
    fun `a late viewer's own below-name line changes only theirs, and nothing once the line hides`() {
        val asked = mutableListOf<BoardViewer>()
        val board = engine.open(steve.id, "Steve") { asked += it }
        board.belowName(text("?")) { viewer -> text(if (viewer == alex.id) "enemy" else "ally") }
        val late = FakeEntity("Player Late")
        packets.join(late, world)
        engine.joined(late.id)
        assertEquals(listOf(late.id), asked.map { it.id })
        listOf(steve, alex, late).forEach { received(it.id) }

        board.belowNameFor(asked.single(), text("enemy"))
        val score = received(late.id).single() as ScoreboardScore
        assertEquals(ScoreFormat.Fixed(text("enemy")), score.format)
        assertTrue(received(steve.id).isEmpty() && received(alex.id).isEmpty())

        board.hideBelowName()
        received(late.id)
        board.belowNameFor(asked.single(), text("ally"))
        assertTrue(received(late.id).isEmpty())
    }

    @Test
    fun `text rendered for a viewer who has come back since is not theirs any more`() {
        val asked = mutableListOf<BoardViewer>()
        val board = engine.open(steve.id, "Steve") { asked += it }
        board.nametag(NametagText(text("?"), text(""))) { NametagText(text("ally"), text("")) }
        board.belowName(text("?")) { text("ally") }
        repeat(2) {
            engine.left(alex.id)
            engine.joined(alex.id)
        }
        received(alex.id)
        val (old, new) = asked.distinct()
        board.nametagFor(old, NametagText(text("old"), text("")))
        board.belowNameFor(old, text("old"))
        assertTrue(received(alex.id).isEmpty())
        board.nametagFor(new, NametagText(text("new"), text("")))
        board.belowNameFor(new, text("new"))
        assertEquals(2, received(alex.id).size)
    }

    @Test
    fun `a line that stayed shown while the server had its slot is seen again once another line is drawn there`() {
        val steves = engine.open(steve.id, "Steve")
        val alexs = engine.open(alex.id, "Alex")
        steves.belowName(text("10"))
        alexs.belowName(text("3"))
        server.belowNameTaken = true
        assertFalse(steves.belowName(text("10")))
        server.belowNameTaken = false
        listOf(steve, alex).forEach { received(it.id) }
        assertTrue(steves.belowName(text("10")))
        val back = listOf(
            DisplayObjective(ScoreboardSlot.BELOW_NAME, "skabc123b"),
            ScoreboardScore("Steve", "skabc123b", 0, format = ScoreFormat.Fixed(text("10"))),
        )
        for (viewer in listOf(steve, alex)) assertEquals(back, received(viewer.id))
    }

    @Test
    fun `a viewer who leaves while a name is sent to them holds nothing of it when they are back`() {
        val engine = BoardEngine(unsteady, server, "abc123").also { it.joined(steve.id) }
        val board = engine.open(steve.id, "Steve")
        fun leaveAt(which: (ClientboundPacket) -> Boolean) {
            unsteady.next = { packet ->
                if (which(packet)) {
                    unsteady.next = { null }
                    engine.left(steve.id)
                }
                null
            }
        }
        leaveAt { it is ScoreboardTeam }
        board.nametag(NametagText(text("a"), text("")))
        engine.joined(steve.id)
        received(steve.id)
        leaveAt { it is ScoreboardObjective }
        board.belowName(text("c"))
        leaveAt { it is ScoreboardObjective }
        board.sidebar(text("Sculk"), rows("One"))
        received(steve.id)

        engine.joined(steve.id)
        board.sidebar(text("Sculk"), rows("One"))
        assertEquals(
            listOf(
                ScoreboardTeam("skabc123t1", ScoreboardTeam.Action.CREATE, text("a"), text(""), listOf("Steve")),
                ScoreboardObjective("skabc123b", ScoreboardObjective.Action.CREATE),
                DisplayObjective(ScoreboardSlot.BELOW_NAME, "skabc123b"),
                ScoreboardScore("Steve", "skabc123b", 0, format = ScoreFormat.Fixed(text("c"))),
                ScoreboardObjective("skabc123s", ScoreboardObjective.Action.CREATE, text("Sculk"), ScoreFormat.Blank),
                DisplayObjective(ScoreboardSlot.SIDEBAR, "skabc123s"),
                ScoreboardScore("skabc123s.0", "skabc123s", 1, text("One")),
            ),
            received(steve.id),
        )
    }

    @Test
    fun `text for one viewer renders while other boards and joins go on, and a viewer who joins meanwhile gets theirs`() {
        val other = engine.open(alex.id, "Alex")
        val board = engine.open(steve.id, "Steve")
        val late = FakeEntity("Player Late")
        packets.join(late, world)
        val rendered = mutableListOf<UUID>()
        board.nametag(NametagText(text("[?] "), text(""))) { viewer ->
            rendered += viewer
            if (rendered.size == 1) {
                // Another region's thread, which the engine must not hold up while a plugin's placeholder runs.
                val elsewhere = thread {
                    engine.joined(late.id)
                    other.nametag(NametagText(text("[A] "), text("")))
                }
                elsewhere.join(5_000)
                assertFalse(elsewhere.isAlive, "the engine was locked while text rendered")
            }
            NametagText(text("[${rendered.indexOf(viewer)}] "), text(""))
        }
        assertEquals(listOf(steve.id, alex.id, late.id), rendered)
        val seen = received(late.id).filterIsInstance<ScoreboardTeam>().filter { it.entries == listOf("Steve") }
        assertEquals(listOf("[2] "), seen.map { plain(it.prefix) })
    }

    /** The connection to Steve alone, where [next] may answer for a packet instead of sending it. */
    private inner class Unsteady : Packets by packets {
        var next: (ClientboundPacket) -> SculkResult<Unit>? = { null }

        override fun send(viewer: UUID, packet: ClientboundPacket, silently: Boolean): SculkResult<Unit> =
            next(packet) ?: packets.send(viewer, packet, silently)

        /** Makes the first packet [which] picks fail once, by its result or by [throwing]. */
        fun failOnce(throwing: Boolean = false, which: (ClientboundPacket) -> Boolean = { true }) {
            next = { packet ->
                if (which(packet)) {
                    next = { null }
                    val failure = IllegalStateException("no room")
                    if (throwing) throw failure
                    SculkFailure.OperationFailed("send", failure)
                } else {
                    null
                }
            }
        }
    }

    private val unsteady = Unsteady()

    private fun boardOverUnsteady() = BoardEngine(unsteady, server, "abc123").also { it.joined(steve.id) }.open(steve.id, "Steve")

    @Test
    fun `a nametag that could not be sent is sent again by the next draw of the same text, created before it is updated`() {
        for (throwing in listOf(false, true)) {
            val board = boardOverUnsteady()
            fun draw(prefix: String) = runCatching { board.nametag(NametagText(text(prefix), text(""))) }
            fun sent() = received(steve.id).map { (it as ScoreboardTeam).action to plain(it.prefix) }
            unsteady.failOnce(throwing)
            draw("a")
            assertTrue(sent().isEmpty())
            draw("b")
            assertEquals(listOf(ScoreboardTeam.Action.CREATE to "b"), sent())
            unsteady.failOnce(throwing)
            draw("c")
            repeat(2) { draw("c") }
            assertEquals(listOf(ScoreboardTeam.Action.UPDATE to "c"), sent())
            board.close()
            received(steve.id)
        }
    }

    @Test
    fun `whichever part of a below-name line could not be sent, the next draw of the same text sends what is missing`() {
        val parts = listOf<(ClientboundPacket) -> Boolean>(
            { it is ScoreboardObjective },
            { it is DisplayObjective },
            { it is ScoreboardScore },
        )
        val all = listOf(
            ScoreboardObjective("skabc123b", ScoreboardObjective.Action.CREATE),
            DisplayObjective(ScoreboardSlot.BELOW_NAME, "skabc123b"),
            ScoreboardScore("Steve", "skabc123b", 0, format = ScoreFormat.Fixed(text("c"))),
        )
        for ((index, part) in parts.withIndex()) {
            val board = boardOverUnsteady()
            unsteady.failOnce(which = part)
            board.belowName(text("c"))
            assertEquals(all.take(index), received(steve.id))
            board.belowName(text("c"))
            assertEquals(all.drop(index), received(steve.id))
            board.belowName(text("c"))
            assertTrue(received(steve.id).isEmpty())
            board.close()
            received(steve.id)
        }
    }

    /** Draws with [part] failing once by its result, then by throwing: that draw says so, and the next sends [missing] of it alone. */
    private fun redraw(part: ClientboundPacket, missing: (throwing: Boolean) -> List<ClientboundPacket>, before: List<SidebarRow>?) {
        for (throwing in listOf(false, true)) {
            val board = boardOverUnsteady()
            before?.let { board.sidebar(text("Before"), it) }
            received(steve.id)
            unsteady.failOnce(throwing) { it == part }
            val complete = runCatching { board.sidebar(text("Sculk"), rows("One", "Two")) }
            assertEquals(if (throwing) null else false, complete.getOrNull(), "$part")
            val sent = received(steve.id)
            assertTrue(sent.none(missing(throwing)::contains), "$part")
            assertTrue(board.sidebar(text("Sculk"), rows("One", "Two")))
            assertEquals(missing(throwing), received(steve.id))
            assertTrue(board.sidebar(text("Sculk"), rows("One", "Two")))
            assertTrue(received(steve.id).isEmpty())
            board.close()
            received(steve.id)
        }
    }

    @Test
    fun `whatever part of a sidebar could not be sent, its draw says so and the next one sends what is missing`() {
        val first = listOf(
            ScoreboardObjective("skabc123s", ScoreboardObjective.Action.CREATE, text("Sculk"), ScoreFormat.Blank),
            DisplayObjective(ScoreboardSlot.SIDEBAR, "skabc123s"),
            ScoreboardScore("skabc123s.0", "skabc123s", 2, text("One")),
            ScoreboardScore("skabc123s.1", "skabc123s", 1, text("Two")),
        )
        // Nothing follows an objective that is not there, or a packet that threw.
        first.forEachIndexed { at, part -> redraw(part, { if (it || at == 0) first.drop(at) else listOf(part) }, before = null) }

        val change = listOf(
            ScoreboardObjective("skabc123s", ScoreboardObjective.Action.UPDATE, text("Sculk"), ScoreFormat.Blank),
            ScoreboardScore("skabc123s.0", "skabc123s", 2, text("One")),
            ScoreboardScore("skabc123s.1", "skabc123s", 1, text("Two")),
            ResetScore("skabc123s.2", "skabc123s"),
        )
        change.forEachIndexed { at, part ->
            redraw(part, { if (it) change.drop(at) else listOf(part) }, before = rows("One", "Two", "Three"))
        }
    }

    @Test
    fun `a sidebar that yielded while its removal could not be sent takes the slot again`() {
        val board = boardOverUnsteady()
        board.sidebar(text("Sculk"), rows("One"))
        server.foreignBoard = true
        unsteady.failOnce { (it as? ScoreboardObjective)?.action == ScoreboardObjective.Action.REMOVE }
        assertFalse(board.sidebar(text("Sculk"), rows("One")))
        received(steve.id)
        server.foreignBoard = false
        assertTrue(board.sidebar(text("Sculk"), rows("One")))
        assertEquals(listOf(DisplayObjective(ScoreboardSlot.SIDEBAR, "skabc123s")), received(steve.id))
    }

    @Test
    fun `an objective whose removal could not be sent is not created again`() {
        val board = boardOverUnsteady()
        board.sidebar(text("Sculk"), rows("One"))
        board.belowName(text("c"))
        for (hide in listOf(board::hideSidebar, board::hideBelowName)) {
            unsteady.failOnce { (it as? ScoreboardObjective)?.action == ScoreboardObjective.Action.REMOVE }
            hide()
        }
        received(steve.id)
        board.sidebar(text("Sculk"), rows("Two"))
        board.belowName(text("d"))
        assertEquals(
            listOf(
                ScoreboardScore("skabc123s.0", "skabc123s", 1, text("Two")),
                ScoreboardScore("Steve", "skabc123b", 0, format = ScoreFormat.Fixed(text("d"))),
            ),
            received(steve.id),
        )
    }

    /** Draws a name during whose second render Steve reconnects, now with [relation] or with none. */
    private fun <T : Any> drawWhileSteveReconnects(relation: String?, build: (String) -> T, draw: (PerViewer<T>) -> Unit) {
        val relations = mutableMapOf(steve.id to "ally", alex.id to "ally")
        var renders = 0
        draw { viewer ->
            if (++renders == 2) {
                engine.left(steve.id)
                engine.joined(steve.id)
                if (relation == null) relations -= steve.id else relations[steve.id] = relation
            }
            relations[viewer]?.let(build)
        }
        assertEquals(3, renders, "both viewers once, and the one who reconnected again")
    }

    @Test
    fun `a viewer who reconnects while the first draw renders gets a text of the new session`() {
        for ((relation, expected) in listOf("enemy" to "enemy", null to "?")) {
            val nametag = engine.open(steve.id, "Steve")
            drawWhileSteveReconnects(relation, { NametagText(text(it), text("")) }) { perViewer ->
                nametag.nametag(NametagText(text("?"), text("")), perViewer)
            }
            assertEquals(listOf(expected), received(steve.id).map { plain((it as ScoreboardTeam).prefix) })
            nametag.close()

            val below = engine.open(steve.id, "Steve")
            drawWhileSteveReconnects(relation, ::text) { below.belowName(text("?"), it) }
            val scores = received(steve.id).filterIsInstance<ScoreboardScore>()
            assertEquals(listOf(ScoreFormat.Fixed(text(expected))), scores.map { it.format })
            below.close()
            received(steve.id)
        }
    }

    @Test
    fun `a late viewer's own text is not sent and the name goes when the server has taken it over meanwhile`() {
        val board = engine.open(steve.id, "Steve")
        board.nametag(NametagText(text("a"), text("b")))
        board.belowName(text("c"))
        listOf(steve, alex).forEach { received(it.id) }

        val viewer = object : BoardViewer {
            override val id = alex.id
        }
        server.teams += "Steve"
        assertFalse(board.nametagFor(viewer, NametagText(text("own"), text("b"))))
        val gone = ScoreboardTeam("skabc123t1", ScoreboardTeam.Action.REMOVE)
        assertEquals(listOf(gone), received(alex.id))
        assertEquals(listOf(gone), received(steve.id))

        server.belowNameTaken = true
        assertFalse(board.belowNameFor(viewer, text("own")))
        val cleared = listOf(ResetScore("Steve", "skabc123b"), ScoreboardObjective("skabc123b", ScoreboardObjective.Action.REMOVE))
        assertEquals(cleared, received(alex.id))
        assertEquals(cleared, received(steve.id))
    }

    @Test
    fun `a nametag that yields renders nobody's text`() {
        val board = engine.open(steve.id, "Steve")
        server.teams += "Steve"
        assertFalse(board.nametag(NametagText(text("[?] "), text(""))) { error("rendered for $it") })
    }

    private fun plain(component: Component): String = PlainTextComponentSerializer.plainText().serialize(component)

    @Test
    fun `a nametag yields while the main board has the player in a team and its own team is removed`() {
        val board = engine.open(steve.id, "Steve")
        board.nametag(NametagText(text("a"), text("b")))
        received(alex.id)
        server.teams += "Steve"
        assertFalse(board.nametag(NametagText(text("a"), text("b"))))
        assertEquals(listOf(ScoreboardTeam("skabc123t1", ScoreboardTeam.Action.REMOVE)), received(alex.id))
        server.teams -= "Steve"
        assertTrue(board.nametag(NametagText(text("a"), text("b"))))
        assertEquals("skabc123t2", (received(alex.id).single() as ScoreboardTeam).name)
    }

    @Test
    fun `below-name lines share one objective that goes when the last line hides`() {
        val steves = engine.open(steve.id, "Steve")
        val alexs = engine.open(alex.id, "Alex")
        steves.belowName(text("10 coins"))
        alexs.belowName(text("3 coins"))
        assertEquals(
            listOf(
                ScoreboardObjective("skabc123b", ScoreboardObjective.Action.CREATE),
                DisplayObjective(ScoreboardSlot.BELOW_NAME, "skabc123b"),
                ScoreboardScore("Steve", "skabc123b", 0, format = ScoreFormat.Fixed(text("10 coins"))),
                ScoreboardScore("Alex", "skabc123b", 0, format = ScoreFormat.Fixed(text("3 coins"))),
            ),
            received(alex.id),
        )
        steves.hideBelowName()
        assertEquals(listOf(ResetScore("Steve", "skabc123b")), received(alex.id))
        alexs.hideBelowName()
        assertEquals(
            listOf(ResetScore("Alex", "skabc123b"), ScoreboardObjective("skabc123b", ScoreboardObjective.Action.REMOVE)),
            received(alex.id),
        )
    }

    @Test
    fun `the below-name line waits while another objective holds the slot`() {
        server.belowNameTaken = true
        assertFalse(engine.open(steve.id, "Steve").belowName(text("x")))
        assertTrue(received(alex.id).isEmpty())
    }

    @Test
    fun `closing the engine removes everything from every client and later calls send nothing`() {
        val board = engine.open(steve.id, "Steve")
        board.sidebar(text("Sculk"), rows("Line"))
        board.nametag(NametagText(text("a"), text("b")))
        board.belowName(text("c"))
        received(steve.id)
        received(alex.id)
        engine.close()
        assertEquals(
            listOf(
                ScoreboardObjective("skabc123s", ScoreboardObjective.Action.REMOVE),
                ScoreboardTeam("skabc123t1", ScoreboardTeam.Action.REMOVE),
                ResetScore("Steve", "skabc123b"),
                ScoreboardObjective("skabc123b", ScoreboardObjective.Action.REMOVE),
            ),
            received(steve.id),
        )
        assertEquals(3, received(alex.id).size)
        assertTrue(board.sidebar(text("Sculk"), rows("Again")))
        board.close()
        assertTrue(received(steve.id).isEmpty())
    }

    @Test
    fun `a viewer who left receives nothing more and a closed board stops drawing`() {
        val board = engine.open(steve.id, "Steve")
        engine.left(alex.id)
        board.nametag(NametagText(text("a"), text("b")))
        assertTrue(received(alex.id).isEmpty())
        board.close()
        board.close()
        assertEquals(2, received(steve.id).size)
        board.nametag(NametagText(text("a"), text("b")))
        assertTrue(received(steve.id).isEmpty())
    }

    private fun rows(vararg lines: String) = lines.map { SidebarRow(text(it)) }
}
