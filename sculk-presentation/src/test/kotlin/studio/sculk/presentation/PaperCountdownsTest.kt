@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.Component
import org.bukkit.Location
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.LocalEventBus
import studio.sculk.execution.SculkScope
import studio.sculk.paper.OwnerTasks
import studio.sculk.testkit.FakeExecutor
import studio.sculk.testkit.RecordingLog
import studio.sculk.text.Text
import java.lang.reflect.Proxy
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/** What the server implementation sends a player, and how it reads movement, without a server. */
class PaperCountdownsTest {
    private val executor = FakeExecutor()
    private val scope = SculkScope.root("plugin", executor) { throw AssertionError("a countdown coroutine failed", it) }
    private val events = LocalEventBus(scope) { _, failure -> throw AssertionError("a handler failed", failure) }
    private val tasks = OwnerTasks(executor, RecordingLog(), "test", stopping = { false })
    private val lanes = ActionBarLanes(events, tasks)
    private val countdowns = PaperCountdowns(events, tasks, Text.DEFAULT, lanes)

    private var location = Location(null, 0.5, 64.0, 0.5)
    private val calls = mutableListOf<Pair<String, Any?>>()
    private val steve = recordingPlayer("Steve")

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> Deferred<T>.awaited(): T {
        executor.tickUntil { isCompleted }
        return getCompleted()
    }

    private fun sent(name: String) = calls.filter { it.first == name }.map { it.second }

    @Test
    fun `turning the head and shifting within the block are not moving, stepping out of it is`() {
        val warmup = scope.async { countdowns.warmup(steve, 5.seconds, show = TimerDisplay.None) }
        executor.tick(10)
        location = Location(null, 0.95, 64.4, 0.05, 170f, -40f)
        executor.tick(10)
        assertEquals(false, warmup.isCompleted)
        location = Location(null, 1.05, 64.4, 0.05)
        assertEquals(WarmupResult.Cancelled(WarmupCancel.MOVE), warmup.awaited())
        assertEquals(emptyList<Pair<String, Any?>>(), calls.filter { !it.first.startsWith("get") })
    }

    @Test
    fun `a boss bar warmup shows one bar, empties it second by second and hides it at the end`() {
        val warmup = scope.async { countdowns.warmup(steve, 2.seconds, show = TimerDisplay.BossBar()) }
        executor.tick(25)
        val bar = sent("showBossBar").single() as BossBar
        assertEquals(0.5f, bar.progress())
        assertEquals(WarmupResult.Completed, warmup.awaited())
        assertSame(bar, sent("hideBossBar").single())
    }

    @Test
    fun `an action bar warmup redraws once a second and blanks the bar when it ends`() {
        scope.async { countdowns.warmup(steve, 3.seconds) }.awaited()
        assertEquals(4, sent("sendActionBar").size)
        assertEquals(Component.empty(), sent("sendActionBar").last())
    }

    @Test
    fun `an action bar warmup holds the bar over the HUD's line and gives the line back when it ends`() {
        val coins = Component.text("Coins: 10")
        lanes.hud(steve, coins)
        val warmup = scope.async { countdowns.warmup(steve, 2.seconds) }
        executor.tick(5)
        lanes.hud(steve, Component.text("Coins: 11"))
        assertEquals(WarmupResult.Completed, warmup.awaited())
        executor.tick(1)
        val sent = sent("sendActionBar")
        assertEquals(coins, sent.first())
        assertEquals(Component.text("Coins: 11"), sent.last())
        assertEquals(1, sent.count { it == Component.text("Coins: 11") })
    }

    @Test
    fun `a countdown shows a title and plays its sound each second on the player's thread, then clears the title`() {
        val countdown = scope.async { countdowns.countdown(3.seconds) { listOf(steve) } }
        assertEquals(CountdownResult.Completed, countdown.awaited())
        executor.tick(2)
        assertEquals(3, sent("showTitle").size)
        assertEquals(listOf(Countdowns.TICK_SOUND, Countdowns.TICK_SOUND, Countdowns.TICK_SOUND), sent("playSound"))
        assertEquals(1, sent("clearTitle").size)
    }

    private fun recordingPlayer(name: String): Player {
        val id = UUID.nameUUIDFromBytes(name.toByteArray())
        return Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            calls += method.name to args?.firstOrNull()
            when (method.name) {
                "getUniqueId" -> id
                "getName" -> name
                "getLocation" -> location
                else -> null
            }
        } as Player
    }
}
