package studio.sculk.chat

import kotlinx.coroutines.CompletableDeferred
import net.kyori.adventure.text.Component
import org.bukkit.Location
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.plugin.Plugin
import org.bukkit.plugin.PluginManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.event.LocalEventBus
import studio.sculk.execution.SculkScope
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PlayerArrivals
import studio.sculk.testkit.FakeClock
import studio.sculk.testkit.FakeExecutor
import studio.sculk.testkit.RecordingLog
import studio.sculk.text.Text
import java.lang.reflect.Proxy
import java.util.UUID

class ChatPrefetchTest {
    private inline fun <reified T> stub(crossinline call: (String) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> call(method.name) } as T

    private val id = UUID.randomUUID()
    private val world = stub<World> { "world" }
    private val manager = stub<PluginManager> { null }
    private val server = stub<Server> { if (it == "getPluginManager") manager else emptyList<Player>() }
    private val plugin = stub<Plugin> { server }
    private val executor = FakeExecutor()
    private val scope = SculkScope.root("chat", executor) { throw AssertionError(it) }
    private val tasks = OwnerTasks(executor, RecordingLog(), "chat", stopping = { false })
    private val arrivals = PlayerArrivals(LocalEventBus(scope) { _, failure -> throw failure }, regionized = false) { emptyList() }
    private val platform = PaperChatPlatform(plugin, tasks, arrivals, scope)
    private val engine = ChatEngine(emptyList(), ChatChannel("global"), ChatSettings(), Text.DEFAULT, FakeClock(), platform)
    private val pending = mutableListOf<CompletableDeferred<String>>()

    init {
        platform.start(engine)
        engine.prefetch {
            val rank = CompletableDeferred<String>()
            pending += rank
            mapOf("rank" to rank.await())
        }
    }

    private fun join(): Player {
        val player = stub<Player> {
            when (it) {
                "getName" -> "Alex"
                "getUniqueId" -> id
                "getLocation" -> Location(world, 0.0, 64.0, 0.0)
                else -> error(it)
            }
        }
        platform.onJoin(PlayerJoinEvent(player, Component.empty()))
        executor.tick()
        return player
    }

    private fun quit(player: Player) {
        platform.onQuit(PlayerQuitEvent(player, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED))
    }

    @Test
    fun `a previous login cannot publish before or after the new login's load`() {
        for (oldFirst in listOf(true, false)) {
            pending.clear()
            quit(join())
            val current = join()
            val order = if (oldFirst) listOf(0, 1) else listOf(1, 0)
            for (index in order) {
                pending[index].complete(if (index == 0) "old" else "new")
                executor.tick()
                val expected = if (pending[1].isCompleted) mapOf("rank" to "new") else emptyMap()
                assertEquals(expected, engine.values.of(id))
            }
            quit(current)
        }
    }

    @Test
    fun `quitting before or after completion leaves no cached values`() {
        val first = join()
        pending[0].complete("first")
        executor.tick()
        assertEquals("first", engine.values.of(id)["rank"])
        quit(first)
        assertEquals(emptyMap<String, Any?>(), engine.values.of(id))
        quit(join())
        pending[1].complete("late")
        executor.tick()
        assertEquals(emptyMap<String, Any?>(), engine.values.of(id))
    }
}
