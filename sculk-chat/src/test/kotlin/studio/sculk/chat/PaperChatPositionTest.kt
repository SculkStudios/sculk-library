package studio.sculk.chat

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent
import net.kyori.adventure.text.Component
import org.bukkit.Location
import org.bukkit.Server
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerJoinEvent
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

/** Where range and world filters think a player is, on a server that fires no respawn or world change event. */
class PaperChatPositionTest {
    private val executor = FakeExecutor()
    private val scope = SculkScope.root("plugin", executor) { throw it }
    private val events = LocalEventBus(scope) { _, failure -> throw failure }

    private val overworld = world("overworld")
    private val nether = world("nether")
    private var location = Location(overworld, 0.0, 64.0, 0.0)
    private var health = 20.0

    private val steveId = UUID.randomUUID()
    private val steve = stub<Player> {
        when (it) {
            "getUniqueId" -> steveId
            "getName" -> "Steve"
            "getLocation" -> location
            "getHealth" -> health
            else -> error(it)
        }
    }
    private val manager = stub<PluginManager> { null }
    private val server = stub<Server> { if (it == "getOnlinePlayers") emptyList<Player>() else manager }
    private val plugin = stub<Plugin> { server }
    private val platform = PaperChatPlatform(
        plugin,
        OwnerTasks(executor, RecordingLog(), "test", stopping = { false }),
        PlayerArrivals(events, regionized = true) { emptyList() },
        scope.child("chat"),
    )

    private fun enter(to: Location) {
        location = to
        executor.run { events.fire(EntityAddToWorldEvent(steve, to.world)) }
    }

    private fun leave() = executor.run { events.fire(EntityRemoveFromWorldEvent(steve, location.world)) }

    private fun seen(): String? = platform.player(steveId)?.position?.let { "${it.world} ${it.x}" }

    @Test
    fun `a player is heard where they are after a world change and after a respawn in the same world`() {
        platform.start(ChatEngine(emptyList(), ChatChannel("global"), ChatSettings(), Text.DEFAULT, FakeClock(), platform))
        enter(location)
        executor.run { platform.onJoin(PlayerJoinEvent(steve, Component.empty())) }
        assertEquals("overworld 0.0", seen())
        leave()
        enter(Location(nether, 8.0, 64.0, 0.0))
        assertEquals("nether 8.0", seen())
        health = 0.0
        leave()
        enter(Location(nether, 90.0, 64.0, 0.0))
        assertEquals("nether 90.0", seen())
        scope.close()
    }

    private fun world(name: String): World {
        val id = UUID.nameUUIDFromBytes(name.toByteArray())
        return stub {
            when (it) {
                "getUID" -> id
                "getName" -> name
                else -> error(it)
            }
        }
    }

    private inline fun <reified T : Any> stub(crossinline call: (String) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                else -> call(method.name)
            }
        } as T
}
