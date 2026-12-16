@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.presentation

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.Style
import org.bukkit.Server
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.PluginManager
import org.bukkit.scoreboard.Scoreboard
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.ResourceScope
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.event.LocalEventBus
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PlayerArrivals
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.testkit.FakeExecutor
import studio.sculk.testkit.RecordingLog
import studio.sculk.text.Text
import java.lang.reflect.Proxy
import java.util.UUID

/** What a player who joins costs the HUDs of everyone already online, counted in template renders. */
class HudJoinTest {
    private val online = LinkedHashMap<UUID, Player>()
    private val server = proxy<Server> { method, args ->
        when (method) {
            "getPlayer" -> if (args[0] == failing) error("lookup failed") else online[args[0]]
            "getPluginManager" -> proxy<PluginManager> { _, _ -> null }
            else -> error(method)
        }
    }
    private val plugin = proxy<Plugin> { method, _ -> if (method == "getName") "Test" else server }
    private val executor = FakeExecutor()
    private val log = RecordingLog()
    private val tasks = OwnerTasks(executor, log, "test", stopping = { false })
    private val scope = SculkScope.root("test", executor) { throw it }
    private val placeholders = PlaceholderRegistry(scope)
    private val boards = JoinBoards()
    private var pairReads = 0
    private var ownReads = 0
    private var failing: UUID? = null

    // Each template here has one tag. A pair's text is parsed in full, and MiniMessage resolves every tag of such a parse twice.
    private val pairRenders get() = pairReads / 2
    private val pairs = mutableListOf<Pair<UUID, UUID>>()

    init {
        placeholders.relational("team:color") {
            pairReads++
            pairs += viewerId(viewer) to viewerId(target)
            "ally"
        }
        placeholders.audience("shop:coins") { (++ownReads).toString() }
    }

    @AfterEach
    fun close() = scope.close()

    private inline fun <reified T> proxy(crossinline call: (String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args ?: emptyArray<Any?>())
        } as T

    private fun viewerId(audience: Any): UUID = (audience as Player).uniqueId

    private fun player(): Player {
        val id = UUID.randomUUID()
        return proxy { method, _ ->
            when (method) {
                "getUniqueId", "getOrDefault" -> id
                "getName" -> "Player"
                "isOnline" -> true
                else -> error(method)
            }
        }
    }

    /** [count] players who each see every other, drawn and idle. */
    private fun warm(count: Int, boards: HudBoards): Huds {
        val main = proxy<Scoreboard> { method, _ -> if (method == "getTeams") emptySet<Any>() else null }
        val arrivals = PlayerArrivals(LocalEventBus(scope) { _, failure -> throw failure }, regionized = false) { emptyList() }
        val drawn = ResourceScope.root("huds")
        val huds = Huds(plugin, tasks, arrivals, drawn, placeholders, Text.DEFAULT, boards, names = NameBoards(tasks) { main })
        repeat(count) { arrive() }
        val layout = hud {
            nametag("<team_color> ", " <team_color>")
            sidebar("Title", "Coins <shop_coins>", "Again <shop_coins>")
        }
        online.values.toList().forEach { huds.show(it, layout).getOrThrow() }
        executor.tick(3)
        reset()
        return huds
    }

    private fun arrive(): UUID = player().let {
        online[it.uniqueId] = it
        this.boards.join(it.uniqueId)
        it.uniqueId
    }

    private fun reset() {
        pairReads = 0
        ownReads = 0
        pairs.clear()
    }

    @Test
    fun `a player who joins is rendered each name around them once and nobody's sidebar draws again`() {
        warm(30, boards)
        val targets = online.keys.toSet()
        val joined = arrive()
        executor.tick(3)
        assertEquals(60, pairRenders, "a prefix and a suffix of 30 names")
        assertEquals(targets.map { joined to it }.toSet(), pairs.toSet())
        assertEquals(0, ownReads)
        assertEquals(emptyList<Any>(), log.errors)
    }

    @Test
    fun `players who join together cost each HUD one task`() {
        warm(30, boards)
        val before = executor.history.size
        repeat(10) { arrive() }
        assertEquals(30, executor.pendingCount)
        executor.tick(3)
        assertEquals(30, executor.history.size - before)
        assertEquals(600, pairRenders)
        assertEquals(0, ownReads)
    }

    @Test
    fun `a placeholder that changes as a player joins draws their name once, with everyone else's`() {
        warm(30, boards)
        arrive()
        placeholders.registered.single { it.key.tag == "team_color" }.invalidate()
        executor.tick(3)
        assertEquals(30 * 31 * 2, pairRenders)
        assertEquals(0, ownReads)
    }

    @Test
    fun `names another plugin took over before a joining viewer got theirs are drawn again once they are free`() {
        warm(2, boards)
        boards.taken = true
        arrive()
        executor.tick(3)
        assertEquals(0, ownReads, "only the names draw")
        boards.taken = false
        boards.drawn = 0
        executor.tick(25)
        assertEquals(2, boards.drawn)
        executor.tick(25)
        assertEquals(2, boards.drawn, "and then they are left alone")
    }

    @Test
    fun `a render that fails for one player who joins is logged and the others who join get their text`() {
        warm(1, boards)
        val joined = List(3) { arrive() }
        failing = joined.first()
        executor.tick(3)
        assertEquals(joined.drop(1).toSet(), boards.own.toSet())
        assertEquals(1, log.errors.size)
    }

    @Test
    fun `a render that fails for one player who joins as a name draws for everyone keeps nobody else's text from them`() {
        warm(1, boards)
        val joined = List(3) { arrive() }
        failing = joined.first()
        boards.ownInDraw.clear()
        placeholders.registered.single { it.key.tag == "team_color" }.invalidate()
        executor.tick(3)
        assertEquals(online.keys - joined.first(), boards.ownInDraw.toSet())
        assertEquals(1, log.errors.size)
    }

    @Test
    fun `a sidebar that did not arrive in full is drawn again a second later, or at once by a refresh`() {
        boards.sidebarArrives = false
        val huds = warm(1, boards)
        boards.sidebars = 0
        executor.tick(25)
        assertEquals(1, boards.sidebars)
        boards.sidebarArrives = true
        huds.hud(online.values.single())?.refresh()
        executor.tick(3)
        assertEquals(2, boards.sidebars)
        executor.tick(45)
        assertEquals(2, boards.sidebars, "and then it is left alone")
    }

    @Test
    fun `boards that know no single viewer still get the whole redraw they ask for`() {
        warm(30, object : HudBoards by boards {})
        arrive()
        executor.tick(3)
        assertEquals(30 * 31 * 2, pairRenders)
        assertEquals(60, ownReads)
    }

    /** Boards that draw nothing, but ask for text as packet boards do: for each viewer, and for one who joins later. */
    private class JoinBoards : ViewerBoards {
        private val viewers = mutableListOf<UUID>()
        private val asking = mutableListOf<(BoardViewer) -> Unit>()
        var taken = false
        var drawn = 0
        var sidebarArrives = true
        var sidebars = 0

        /** Who was given their own text alone, and who in a draw for everyone. */
        val own = mutableListOf<UUID>()
        val ownInDraw = mutableListOf<UUID>()

        fun join(viewer: UUID) {
            viewers += viewer
            val client = object : BoardViewer {
                override val id = viewer
            }
            asking.toList().forEach { it(client) }
        }

        override fun attach(player: Player, redraw: () -> Unit): HudBoard = open(player) { redraw() }

        override fun open(player: Player, appeared: (viewer: BoardViewer) -> Unit): ViewerBoard {
            asking += appeared
            return object : ViewerBoard {
                override fun sidebar(title: Component, rows: List<SidebarRow>, numberStyle: Style?): Boolean {
                    sidebars++
                    return sidebarArrives
                }

                override fun nametag(text: NametagText, perViewer: PerViewer<NametagText>?): Boolean {
                    if (taken) return false
                    drawn++
                    viewers.forEach { if (perViewer?.forViewer(it) != null) ownInDraw += it }
                    return true
                }

                override fun belowName(text: Component, perViewer: PerViewer<Component>?): Boolean = true

                override fun nametagFor(viewer: BoardViewer, text: NametagText): Boolean {
                    own += viewer.id
                    return !taken
                }

                override fun belowNameFor(viewer: BoardViewer, text: Component): Boolean = !taken

                override fun hideSidebar() = Unit

                override fun hideNametag() = Unit

                override fun hideBelowName() = Unit

                override fun close() = Unit
            }
        }
    }
}
