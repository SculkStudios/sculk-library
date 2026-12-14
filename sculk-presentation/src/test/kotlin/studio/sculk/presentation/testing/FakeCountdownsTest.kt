@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation.testing

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.paper.ref
import studio.sculk.presentation.CountdownCancel
import studio.sculk.presentation.CountdownResult
import studio.sculk.presentation.Countdowns
import studio.sculk.presentation.TimerDisplay
import studio.sculk.presentation.WarmupCancel
import studio.sculk.presentation.WarmupResult
import studio.sculk.testkit.FakeExecutor
import java.lang.reflect.Proxy
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class FakeCountdownsTest {
    private val executor = FakeExecutor()
    private val failures = mutableListOf<Throwable>()
    private val scope = SculkScope.root("plugin", executor) { failures += it }
    private val countdowns = FakeCountdowns()
    private val plain = PlainTextComponentSerializer.plainText()

    private val steve = player("Steve")
    private val alex = player("Alex")

    private fun <T> start(block: suspend () -> T): Deferred<T> = scope.async { block() }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> Deferred<T>.awaited(): T {
        executor.tickUntil { isCompleted }
        return getCompleted()
    }

    private fun secondsShown(player: Player) = countdowns.shown.filter { it.player == player.uniqueId }.map { it.seconds }

    @Test
    fun `a warmup nothing interrupts completes after its whole duration, showing each second once`() {
        val warmup = start { countdowns.warmup(steve, 3.seconds) }
        // One tick to start in the plugin's home context and one to reach the player; the wait is 60 ticks after that.
        executor.tick(62)
        assertFalse(warmup.isCompleted)
        assertTrue(countdowns.isWarmingUp(steve))
        executor.tick(1)
        assertEquals(WarmupResult.Completed, warmup.awaited())
        assertEquals(listOf(3, 2, 1), secondsShown(steve))
        assertEquals("Hold still: 3s", plain.serialize(countdowns.shown.first().text))
        assertFalse(countdowns.isShowing(steve))
        assertFalse(countdowns.isWarmingUp(steve))
    }

    @Test
    fun `stepping into another block cancels a warmup that cancels on moving`() {
        val warmup = start { countdowns.warmup(steve, 5.seconds) }
        executor.tick(30)
        countdowns.move(steve)
        assertEquals(WarmupResult.Cancelled(WarmupCancel.MOVE), warmup.awaited())
        assertFalse(countdowns.isShowing(steve))
    }

    @Test
    fun `a warmup that does not cancel on moving ignores it`() {
        val warmup = start { countdowns.warmup(steve, 1.seconds, cancelOn = setOf(WarmupCancel.DAMAGE)) }
        executor.tick(5)
        countdowns.move(steve)
        assertEquals(WarmupResult.Completed, warmup.awaited())
    }

    @Test
    fun `damage cancels by default, while attacking cancels only a warmup that lists it`() {
        val hurt = start { countdowns.warmup(steve, 5.seconds) }
        val fighting = start { countdowns.warmup(alex, 5.seconds, cancelOn = setOf(WarmupCancel.ATTACK)) }
        executor.tick(10)
        countdowns.attack(steve)
        countdowns.damage(alex)
        executor.tick(10)
        assertFalse(hurt.isCompleted)
        assertFalse(fighting.isCompleted)
        countdowns.damage(steve)
        countdowns.attack(alex)
        assertEquals(WarmupResult.Cancelled(WarmupCancel.DAMAGE), hurt.awaited())
        assertEquals(WarmupResult.Cancelled(WarmupCancel.ATTACK), fighting.awaited())
    }

    @Test
    fun `a player removed from the server ends their warmup as quitting`() {
        val warmup = start { countdowns.warmup(steve, 5.seconds) }
        executor.tick(10)
        executor.remove(steve.ref)
        assertEquals(WarmupResult.Cancelled(WarmupCancel.QUIT), warmup.awaited())
        assertFalse(countdowns.isWarmingUp(steve))
    }

    @Test
    fun `quitting ends a warmup even when it lists nothing to cancel on`() {
        val warmup = start { countdowns.warmup(steve, 5.seconds, cancelOn = emptySet()) }
        executor.tick(10)
        countdowns.damage(steve)
        countdowns.quit(steve)
        assertEquals(WarmupResult.Cancelled(WarmupCancel.QUIT), warmup.awaited())
    }

    @Test
    fun `a second warmup for the same player replaces the first`() {
        val first = start { countdowns.warmup(steve, 5.seconds) }
        executor.tick(10)
        val second = start { countdowns.warmup(steve, 1.seconds) }
        assertEquals(WarmupResult.Cancelled(WarmupCancel.REPLACED), first.awaited())
        assertEquals(WarmupResult.Completed, second.awaited())
        assertFalse(countdowns.isShowing(steve))
    }

    @Test
    fun `closing the scope a warmup was given cancels it, and a closed scope cancels it at once`() {
        val game = scope.child("game")
        val warmup = start { countdowns.warmup(steve, 5.seconds, scope = game) }
        executor.tick(10)
        game.close()
        assertEquals(WarmupResult.Cancelled(WarmupCancel.SCOPE_CLOSED), warmup.awaited())
        val late = start { countdowns.warmup(alex, 5.seconds, scope = game) }
        assertEquals(WarmupResult.Cancelled(WarmupCancel.SCOPE_CLOSED), late.awaited())
        assertTrue(secondsShown(alex).isEmpty())
    }

    @Test
    fun `a warmup of no time completes at once and shows nothing`() {
        assertEquals(WarmupResult.Completed, executor.run { countdowns.warmup(steve, Duration.ZERO) })
        assertTrue(countdowns.shown.isEmpty())
    }

    @Test
    fun `cancelling the caller takes the display down and ends the warmup`() {
        val warmup = start { countdowns.warmup(steve, 5.seconds) }
        executor.tick(10)
        assertTrue(countdowns.isShowing(steve))
        warmup.cancel()
        executor.tickUntil { !countdowns.isWarmingUp(steve) }
        assertFalse(countdowns.isShowing(steve))
        assertEquals(emptyList<Throwable>(), failures)
    }

    @Test
    fun `values enter the display as placeholders, never as markup`() {
        val show = TimerDisplay.BossBar("Going to <home> in <seconds>", values = mapOf("home" to "<red>base"))
        start { countdowns.warmup(steve, 1.seconds, show = show) }.awaited()
        assertEquals("Going to <red>base in 1", plain.serialize(countdowns.shown.single().text))
    }

    @Test
    fun `a countdown shows every second to its audience with a sound, then completes`() {
        val audience = mutableListOf(steve, alex)
        val countdown = start { countdowns.countdown(3.seconds) { audience } }
        assertEquals(CountdownResult.Completed, countdown.awaited())
        assertEquals(listOf(3, 2, 1), secondsShown(steve))
        assertEquals(listOf(3, 2, 1), secondsShown(alex))
        assertEquals(6, countdowns.sounds.size)
        assertTrue(countdowns.sounds.all { it.second == Countdowns.TICK_SOUND })
        assertFalse(countdowns.isShowing(steve))
    }

    @Test
    fun `a countdown reads its audience each second, showing joiners and clearing leavers`() {
        val audience = mutableListOf(steve)
        val countdown = start { countdowns.countdown(3.seconds, sound = null) { audience.toList() } }
        executor.tick(10)
        audience.remove(steve)
        audience.add(alex)
        executor.tick(20)
        assertFalse(countdowns.isShowing(steve))
        assertTrue(countdowns.isShowing(alex))
        assertEquals(CountdownResult.Completed, countdown.awaited())
        assertEquals(listOf(3), secondsShown(steve))
        assertEquals(listOf(2, 1), secondsShown(alex))
        assertTrue(countdowns.sounds.isEmpty())
    }

    @Test
    fun `a countdown ends when its condition holds and takes its display down`() {
        var players = 2
        val countdown = start { countdowns.countdown(10.seconds, cancelWhen = { players < 2 }) { listOf(steve) } }
        executor.tick(30)
        players = 1
        assertEquals(CountdownResult.Cancelled(CountdownCancel.CONDITION), countdown.awaited())
        assertFalse(countdowns.isShowing(steve))
        assertEquals(listOf(10, 9), secondsShown(steve))
    }

    @Test
    fun `a countdown ends when its scope closes`() {
        val game = scope.child("game")
        val countdown = start { countdowns.countdown(10.seconds, scope = game) { listOf(steve) } }
        executor.tick(5)
        game.close()
        assertEquals(CountdownResult.Cancelled(CountdownCancel.SCOPE_CLOSED), countdown.awaited())
    }

    private fun player(name: String): Player {
        val id = UUID.nameUUIDFromBytes(name.toByteArray())
        lateinit var self: Player
        self = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getUniqueId" -> id
                "getName" -> name
                "equals" -> self === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(self)
                else -> null
            }
        } as Player
        return self
    }
}
