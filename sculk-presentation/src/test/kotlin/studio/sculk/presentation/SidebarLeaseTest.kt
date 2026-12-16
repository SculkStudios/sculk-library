@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation

import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import org.bukkit.scoreboard.Objective
import org.bukkit.scoreboard.Score
import org.bukkit.scoreboard.Scoreboard
import org.bukkit.scoreboard.Team
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.paper.OwnerTasks
import studio.sculk.testkit.FakeExecutor
import studio.sculk.testkit.RecordingLog
import java.lang.reflect.Proxy
import java.util.UUID

class SidebarLeaseTest {
    private inline fun <reified T> stub(crossinline call: (String, Array<out Any?>?) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args -> call(method.name, args) } as T

    private val executor = FakeExecutor()
    private val tasks = OwnerTasks(executor, RecordingLog(), "test", stopping = { false })
    private val writes = mutableListOf<String>()
    private val team = stub<Team> { method, _ -> if (method == "hasEntry") true else null }

    private fun board(name: String) = stub<Scoreboard> { method, _ ->
        when (method) {
            "getEntryTeam" -> null
            "getTeam" -> team.also { writes += name }
            else -> error(method)
        }
    }

    private val main = board("main")
    private val foreign = board("foreign")
    private val names = NameBoards(tasks) { main }
    private val id = UUID.randomUUID()
    private var current = main
    private val assignments = mutableListOf<Scoreboard>()
    private val player = stub<Player> { method, args ->
        when (method) {
            "getUniqueId" -> id

            "isOnline" -> true

            "getScoreboard" -> current

            "setScoreboard" -> {
                current = requireNotNull(args)[0] as Scoreboard
                assignments += current
            }

            else -> error(method)
        }
    }

    private val score = stub<Score> { method, _ -> if (method == "isScoreSet") false else error(method) }
    private val objective = stub<Objective> { method, _ -> if (method == "getScore") score else null }
    private var created = 0
    private val shown = Shown.Sidebar(Component.empty(), emptyList())

    private fun sink() = PaperSink(tasks, player, names) { board("board${++created}") to objective }

    private fun changeName() {
        writes.clear()
        names.nametag("Alex", Shown.Nametag(Component.text(created), Component.empty()))
        executor.tick()
    }

    @Test
    fun `closing before creation leaves the main board alone and cannot displace a replacement`() {
        val first = sink()
        first.sidebar(shown)
        first.release()
        executor.tick(2)
        assertEquals(0, created)
        assertEquals(0, assignments.size)
        assertSame(main, current)
        changeName()
        assertEquals(listOf("main"), writes)

        val second = sink()
        second.sidebar(shown)
        second.release()
        sink().sidebar(shown)
        executor.tick(2)
        assertEquals(1, created)
        assertSame(assignments.single(), current)
        changeName()
        assertEquals(listOf("main", "board1"), writes)
    }

    @Test
    fun `closing during creation or before assignment leaves no board receiving names`() {
        lateinit var first: PaperSink
        first = PaperSink(tasks, player, names) {
            first.release()
            board("cancelled") to objective
        }
        first.sidebar(shown)
        executor.tick(2)
        val second = sink()
        second.sidebar(shown)
        executor.tick()
        second.release()
        executor.tick()
        assertEquals(0, assignments.size)
        assertSame(main, current)
        changeName()
        assertEquals(listOf("main"), writes)
    }

    @Test
    fun `a foreign board that wins before assignment leaves the sidebar due for retry`() {
        val sink = sink()
        var visible = true
        val layout = hud { sidebar("Title", showWhen = { visible }) }
        val engine = HudEngine(layout, player, { Rendered(Component.empty(), emptySet()) }, sink)
        engine.wake(0)
        executor.tick()
        current = foreign
        executor.tick()
        assertSame(foreign, current)
        current = main
        engine.wake(20)
        visible = false
        engine.wake(21)
        executor.tick(2)
        assertSame(main, current)
        assertEquals(0, assignments.size)
        visible = true
        engine.wake(40)
        executor.tick(2)
        assertSame(assignments.single(), current)
    }

    @Test
    fun `only the main and currently leased boards receive name changes after displacement`() {
        val sink = sink()
        repeat(3) {
            sink.sidebar(shown)
            executor.tick(2)
            changeName()
            assertEquals(listOf("main", "board${it + 1}"), writes)
            current = foreign
            assertFalse(sink.sidebar(shown))
            changeName()
            assertSame(foreign, current)
            assertEquals(listOf("main"), writes)
            current = main
        }
        sink.sidebar(shown)
        executor.tick(2)
        sink.release()
        changeName()
        assertSame(main, current)
        assertEquals(listOf("main"), writes)
    }
}
