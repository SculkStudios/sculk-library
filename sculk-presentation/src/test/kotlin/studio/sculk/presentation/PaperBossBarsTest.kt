@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.LocalEventBus
import studio.sculk.execution.SculkScope
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PlayerArrivals
import studio.sculk.testkit.FakeExecutor
import studio.sculk.testkit.RecordingLog
import studio.sculk.text.Text
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.time.Duration.Companion.seconds

/** What a shared bar sends each player on a server, and when, without one. */
class PaperBossBarsTest {
    private val executor = FakeExecutor()
    private val scope = SculkScope.root("plugin", executor) { throw AssertionError("a coroutine failed", it) }
    private val events = LocalEventBus(scope) { _, failure -> throw AssertionError("a handler failed", failure) }
    private val online = mutableListOf<Player>()
    private val tasks = OwnerTasks(executor, RecordingLog(), "test", stopping = { false })
    private val bars = bars(regionized = false)

    private val calls = mutableListOf<Triple<String, String, Any?>>()
    private val inNether = mutableSetOf<String>()
    private val steve = player("Steve").also { online += it }
    private val alex = player("Alex").also { online += it }

    private fun bars(regionized: Boolean) =
        PaperBossBars(events, PlayerArrivals(events, regionized) { emptyList() }, tasks, Text.DEFAULT, scope) { online.toList() }

    private fun shown(name: String) = calls.filter { it.first == "showBossBar" && it.second == name }.map { it.third }

    private fun hidden(name: String) = calls.filter { it.first == "hideBossBar" && it.second == name }.map { it.third }

    private fun fire(event: Any) {
        executor.run { events.fire(event) }
    }

    @Test
    fun `a bar for everyone shows one shared bar to each player online and to each who joins`() {
        val event = bars.show("<primary>Double votes")
        executor.tick(1)
        val sam = player("Sam").also { online += it }
        fire(PlayerJoinEvent(sam, Component.empty()))
        assertEquals(setOf(steve.uniqueId, alex.uniqueId, sam.uniqueId), event.viewers)
        val bar = shown("Steve").single()
        assertSame(bar, shown("Alex").single())
        assertSame(bar, shown("Sam").single())
    }

    @Test
    fun `a player who leaves is taken off the bar and the bar is hidden from everyone when it closes`() {
        val event = bars.show("Event")
        executor.tick(1)
        fire(PlayerQuitEvent(alex, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED))
        assertEquals(setOf(steve.uniqueId), event.viewers)
        event.close()
        executor.tick(1)
        assertFalse(event.isOpen)
        assertEquals(1, hidden("Steve").size)
        assertEquals(1, hidden("Alex").size)
    }

    @Test
    fun `a matching bar is asked again when a player changes world`() {
        val nether = bars.show("Nether event", BarViewers.Matching { it.name in inNether })
        executor.tick(1)
        assertEquals(emptySet<UUID>(), nether.viewers)
        inNether += "Steve"
        fire(PlayerChangedWorldEvent(steve, world("overworld")))
        assertEquals(setOf(steve.uniqueId), nether.viewers)
    }

    @Test
    fun `a matching bar is asked again on a server that only says a player entered another world`() {
        val nether = bars(regionized = true).show("Nether event", BarViewers.Matching { it.name in inNether })
        executor.tick(1)
        fire(EntityAddToWorldEvent(steve, world("overworld")))
        inNether += "Steve"
        fire(EntityAddToWorldEvent(steve, world("overworld")))
        assertEquals(emptySet<UUID>(), nether.viewers)
        fire(EntityAddToWorldEvent(steve, world("nether")))
        assertEquals(setOf(steve.uniqueId), nether.viewers)
    }

    @Test
    fun `a chosen bar shows only to the players added`() {
        val arena = bars.show("Arena", BarViewers.Chosen)
        arena.add(alex)
        executor.tick(1)
        assertEquals(setOf(alex.uniqueId), arena.viewers)
        assertEquals(emptyList<Any?>(), shown("Steve"))
    }

    @Test
    fun `changing the title, progress and colour changes the one bar every viewer has`() {
        val event = bars.show("Event", progress = 2f)
        executor.tick(1)
        event.title("<name> left", mapOf("name" to "<red>Alex"))
        event.progress(0.25f)
        event.color(BossBar.Color.RED)
        val bar = shown("Steve").single() as BossBar
        assertEquals("<red>Alex left", PlainTextComponentSerializer.plainText().serialize(bar.name()))
        assertEquals(0.25f, bar.progress())
        assertEquals(BossBar.Color.RED, event.color)
    }

    @Test
    fun `a bar shown for a duration closes once it passes, and expiring it again restarts the time`() {
        val bar = bars.show("Votes", 2.seconds)
        executor.tick(39)
        assertTrue(bar.isOpen)
        bar.expireAfter(2.seconds)
        executor.tick(20)
        assertTrue(bar.isOpen)
        executor.tick(25)
        assertFalse(bar.isOpen)
        assertEquals(1, hidden("Steve").size)
    }

    @Test
    fun `closing the scope a bar belongs to takes it down`() {
        val round = scope.child("round")
        val bar = bars.show("Round", scope = round)
        executor.tick(1)
        round.close()
        executor.tick(1)
        assertFalse(bar.isOpen)
        assertEquals(1, hidden("Steve").size)
    }

    @Test
    fun `viewers shown and hidden on their own threads never overlap a change made on another thread`() {
        // Paper's bar keeps its viewers in a plain set and sends each change to them, so a show, a hide and a change must never overlap.
        val inside = AtomicInteger()
        val overlaps = AtomicInteger()
        val watched = AtomicBoolean()
        fun critical() {
            if (inside.incrementAndGet() != 1) overlaps.incrementAndGet()
            repeat(SPINS) { Thread.onSpinWait() }
            inside.decrementAndGet()
        }
        val watcher = object : BossBar.Listener {
            override fun bossBarNameChanged(bar: BossBar, oldName: Component, newName: Component) = critical()

            override fun bossBarProgressChanged(bar: BossBar, oldProgress: Float, newProgress: Float) = critical()
        }
        fun viewer(name: String): Player {
            val id = UUID.nameUUIDFromBytes(name.toByteArray())
            return Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
                when (method.name) {
                    "getUniqueId" -> id

                    "showBossBar", "hideBossBar" -> {
                        val bar = args?.firstOrNull() as BossBar
                        if (watched.compareAndSet(false, true)) bar.addListener(watcher)
                        critical()
                        null
                    }

                    else -> null
                }
            } as Player
        }
        online.clear()
        val shared = bars.show("Round") as PaperSharedBossBar
        val viewers = (1..3).map { viewer("Player$it") }
        val start = CountDownLatch(1)
        val failures = ConcurrentLinkedQueue<Throwable>()
        val threads = viewers.map { player ->
            thread {
                start.await()
                runCatching {
                    repeat(ROUNDS) {
                        shared.joined(player)
                        shared.left(player)
                    }
                }.onFailure(failures::add)
            }
        } + thread {
            start.await()
            runCatching {
                repeat(ROUNDS) { round ->
                    shared.title("Round <n>", mapOf("n" to round))
                    shared.progress(round % 2f)
                }
            }.onFailure(failures::add)
        }
        start.countDown()
        threads.forEach(Thread::join)
        assertEquals(emptyList<Throwable>(), failures.toList())
        assertTrue(watched.get())
        assertEquals(0, overlaps.get())
    }

    private fun world(name: String): World {
        val id = UUID.nameUUIDFromBytes(name.toByteArray())
        return Proxy.newProxyInstance(World::class.java.classLoader, arrayOf(World::class.java)) { _, method, _ ->
            if (method.name == "getUID") id else null
        } as World
    }

    private fun player(name: String): Player {
        val id = UUID.nameUUIDFromBytes(name.toByteArray())
        return Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            calls += Triple(method.name, name, args?.firstOrNull())
            when (method.name) {
                "getUniqueId" -> id
                "getName" -> name
                else -> null
            }
        } as Player
    }

    private companion object {
        const val ROUNDS = 2_000
        const val SPINS = 50
    }
}
