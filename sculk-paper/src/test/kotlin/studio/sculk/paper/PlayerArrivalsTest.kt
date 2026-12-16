@file:OptIn(SculkExperimental::class)

package studio.sculk.paper

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent
import kotlinx.coroutines.runBlocking
import net.kyori.adventure.text.Component
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.LocalEventBus
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeExecutor
import java.lang.reflect.Proxy
import java.util.UUID

/** What the server does to a player, event by event, and what a module hears of it. */
class PlayerArrivalsTest {
    private val failures = mutableListOf<Throwable>()
    private val scope = SculkScope.root("plugin", FakeExecutor()) { failures += it }
    private val events = LocalEventBus(scope) { _, failure -> failures += failure }
    private val online = mutableListOf<Player>()
    private val heard = mutableListOf<String>()

    private val overworld = world("overworld")
    private val nether = world("nether")

    private inner class Someone(val name: String, var world: World) {
        val id: UUID = UUID.nameUUIDFromBytes(name.toByteArray())
        var health = 20.0
        var connected = true
        var location = Location(world, 0.0, 64.0, 0.0)
        val player = stub<Player> {
            when (it) {
                "getUniqueId" -> id
                "getName" -> name
                "getHealth" -> health
                "getWorld" -> world
                "getLocation" -> location
                "isConnected" -> connected
                else -> error(it)
            }
        }

        // The order of Folia's ServerPlayer: out of the world, healed if dead, moved, into the world.
        fun leave() = fire(EntityRemoveFromWorldEvent(player, world))

        fun enter(to: World, x: Double = 0.0) {
            health = 20.0
            world = to
            location = Location(to, x, 64.0, 0.0)
            fire(EntityAddToWorldEvent(player, to))
        }

        fun quit() {
            connected = false
            fire(PlayerQuitEvent(player, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED))
            leave()
        }
    }

    private fun fire(event: Any) {
        runBlocking { events.fire(event) }
    }

    private fun follow(regionized: Boolean, scope: SculkScope = this.scope) = PlayerArrivals(events, regionized) { online }.follow(
        scope.resources,
        respawned = { player, to -> heard += "${player.name} respawned in ${to.world.name} at ${to.blockX}" },
    ) { player, from -> heard += "${player.name} left ${from.name}" }

    private fun joined(name: String): Someone = Someone(name, overworld).also { it.enter(overworld) }

    @Test
    fun `a player entering another world is reported once, with the world they left`() {
        follow(regionized = true)
        val steve = joined("Steve")
        steve.leave()
        steve.enter(nether)
        assertEquals(listOf("Steve left overworld"), heard)
    }

    @Test
    fun `a teleport between regions of one world and a join are neither a world change nor a respawn`() {
        follow(regionized = true)
        val steve = joined("Steve")
        steve.leave()
        steve.enter(overworld, x = 5_000.0)
        assertEquals(emptyList<String>(), heard)
    }

    @Test
    fun `a respawn in the world they died in is reported once, with where they come back`() {
        follow(regionized = true)
        val steve = joined("Steve")
        steve.health = 0.0
        steve.leave()
        steve.enter(overworld, x = 7.0)
        steve.leave()
        steve.enter(overworld, x = 9.0)
        assertEquals(listOf("Steve respawned in overworld at 7"), heard)
    }

    @Test
    fun `a respawn in another world is reported as a respawn, then as a world change`() {
        follow(regionized = true)
        val steve = joined("Steve")
        steve.leave()
        steve.enter(nether)
        heard.clear()
        steve.health = 0.0
        steve.leave()
        steve.enter(overworld, x = 7.0)
        assertEquals(listOf("Steve respawned in overworld at 7", "Steve left nether"), heard)
    }

    @Test
    fun `a player online before anyone follows them is known by the world they are in`() {
        val steve = Someone("Steve", nether).also { online += it.player }
        follow(regionized = true)
        steve.leave()
        steve.enter(overworld)
        assertEquals(listOf("Steve left nether"), heard)
    }

    @Test
    fun `a player who quits is forgotten, so joining again in another world is no change`() {
        follow(regionized = true)
        val steve = joined("Steve")
        steve.quit()
        steve.enter(nether)
        assertEquals(emptyList<String>(), heard)
    }

    @Test
    fun `a player who is already disconnected when following starts is not kept`() {
        val steve = Someone("Steve", overworld).also { online += it.player }
        steve.connected = false
        follow(regionized = true)
        steve.leave()
        steve.enter(nether)
        assertEquals(emptyList<String>(), heard)
    }

    @Test
    fun `an entity that is no player is never reported`() {
        follow(regionized = true)
        val pig = stub<Entity> { error(it) }
        fire(EntityAddToWorldEvent(pig, overworld))
        fire(EntityRemoveFromWorldEvent(pig, overworld))
        fire(EntityAddToWorldEvent(pig, nether))
        assertEquals(emptyList<String>(), heard)
        assertEquals(emptyList<Throwable>(), failures)
    }

    @Test
    fun `a regionized server that also fires Paper's events reports nothing twice`() {
        follow(regionized = true)
        val steve = joined("Steve")
        steve.health = 0.0
        fire(respawn(steve, nether))
        steve.leave()
        steve.enter(nether)
        fire(PlayerChangedWorldEvent(steve.player, overworld))
        assertEquals(listOf("Steve respawned in nether at 0", "Steve left overworld"), heard)
    }

    @Test
    fun `Paper's own events are reported as they fire and its world additions are not`() {
        follow(regionized = false)
        val steve = joined("Steve")
        steve.health = 0.0
        fire(respawn(steve, nether))
        assertEquals(listOf("Steve respawned in nether at 3"), heard)
        steve.leave()
        steve.enter(nether)
        assertEquals(1, heard.size)
        fire(PlayerChangedWorldEvent(steve.player, overworld))
        assertEquals(listOf("Steve respawned in nether at 3", "Steve left overworld"), heard)
    }

    @Test
    fun `a failing respawn report does not swallow the world change`() {
        PlayerArrivals(events, regionized = true) { online }
            .follow(scope.resources, respawned = { _, _ -> error("broken") }) { player, _ -> heard += player.name }
        val steve = joined("Steve")
        steve.health = 0.0
        steve.leave()
        steve.enter(nether)
        assertEquals(listOf("Steve"), heard)
        assertEquals(listOf("broken"), failures.map { it.message })
    }

    @Test
    fun `following ends with its scope and leaves no handler behind`() {
        listOf(true, false).forEach { regionized ->
            val child = scope.child("module")
            follow(regionized, child)
            child.close()
            assertEquals(0, events.handlers().size, "regionized=$regionized")
            follow(regionized).close()
            assertEquals(0, events.handlers().size, "regionized=$regionized")
        }
    }

    @Suppress("DEPRECATION")
    private fun respawn(who: Someone, to: World) =
        PlayerRespawnEvent(who.player, Location(to, 3.0, 64.0, 0.0), false, false, PlayerRespawnEvent.RespawnReason.DEATH)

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
