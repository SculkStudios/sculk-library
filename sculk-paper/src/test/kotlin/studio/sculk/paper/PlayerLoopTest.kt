package studio.sculk.paper

import kotlinx.coroutines.runBlocking
import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerJoinEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.event.LocalEventBus
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.testkit.FakeExecutor
import java.lang.reflect.Proxy
import java.util.UUID

class PlayerLoopTest {
    private val executor = FakeExecutor()
    private val failures = mutableListOf<Throwable>()
    private val scope = SculkScope.root("plugin", executor) { failures += it }
    private val events = LocalEventBus(scope) { _, failure -> failures += failure }
    private val runs = mutableListOf<Pair<String, Long>>()
    private val loop = PlayerLoop(scope, events, periodTicks = 10) { player ->
        check(executor.owns(ExecutionContext.Entity(player.ref))) { "${player.name} ran off their own thread" }
        runs += player.name to executor.currentTick
    }

    private fun join(player: Player) = runBlocking { events.fire(PlayerJoinEvent(player, Component.empty())) }

    @Test
    fun `every player runs on their own thread each period, spread over the period`() {
        loop.startAll(listOf(steve, alex))
        executor.tick(21)
        assertEquals(listOf("Steve" to 1L, "Alex" to 2L, "Steve" to 11L, "Alex" to 12L, "Steve" to 21L), runs)
        assertEquals(emptyList<Throwable>(), failures)
    }

    @Test
    fun `a player who joins later starts, and a player who quits stops`() {
        loop.startAll(listOf(steve))
        join(alex)
        executor.tick(10)
        executor.remove(steve.ref)
        executor.tick(20)
        assertEquals(listOf("Steve" to 1L, "Alex" to 2L, "Alex" to 12L, "Alex" to 22L), runs)
        // A quitting player's loop is abandoned on the sculk-abandoned thread, so it leaves the map from there.
        eventually { loop.running == 1 }
    }

    @Test
    fun `a player both in the first snapshot and joining is run once a period`() {
        loop.startAll(listOf(steve))
        join(steve)
        executor.tick(20)
        assertEquals(listOf("Steve" to 1L, "Steve" to 11L), runs)
    }

    @Test
    fun `a player who rejoins runs from the new session, once`() {
        loop.startAll(listOf(steve))
        executor.tick(5)
        val returned = player("Steve")
        join(returned)
        executor.tick(20)
        assertEquals(listOf("Steve" to 1L, "Steve" to 7L, "Steve" to 17L), runs)
        assertEquals(1, loop.running)
    }

    @Test
    fun `closing the handle stops every loop and ignores later joins`() {
        loop.startAll(listOf(steve))
        executor.tick(1)
        loop.handle.close()
        join(alex)
        executor.tick(30)
        assertEquals(listOf("Steve" to 1L), runs)
        assertEquals(0, loop.running)
        assertEquals(0, executor.pendingCount)
    }

    @Test
    fun `closing the scope stops the loops with it`() {
        loop.startAll(listOf(steve, alex))
        scope.close()
        executor.tick(30)
        assertTrue(runs.isEmpty())
    }

    @Test
    fun `a run that throws is reported and that player keeps their schedule`() {
        var thrown = false
        val failing = PlayerLoop(scope, events, periodTicks = 5) {
            if (!thrown) {
                thrown = true
                error("one bad run")
            }
            runs += it.name to executor.currentTick
        }
        failing.startAll(listOf(steve))
        executor.tick(11)
        assertEquals(listOf("Steve" to 6L, "Steve" to 11L), runs)
        assertEquals(listOf("one bad run"), failures.map { it.message })
    }

    private fun eventually(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 2_000_000_000L
        while (!condition()) {
            check(System.nanoTime() < deadline) { "The condition did not hold within two seconds." }
            Thread.sleep(5)
        }
    }

    private val steve = player("Steve")
    private val alex = player("Alex")

    private fun player(name: String): Player {
        val id = UUID.nameUUIDFromBytes(name.toByteArray())
        lateinit var self: Player
        self = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getUniqueId" -> id
                "getName" -> name
                "equals" -> self === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(self)
                "toString" -> "Player $name"
                else -> null
            }
        } as Player
        return self
    }
}
