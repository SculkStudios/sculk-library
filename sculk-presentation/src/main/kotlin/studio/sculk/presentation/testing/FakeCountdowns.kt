@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation.testing

import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.EntityRef
import studio.sculk.execution.SculkScope
import studio.sculk.paper.ref
import studio.sculk.presentation.CountdownEngine
import studio.sculk.presentation.CountdownResult
import studio.sculk.presentation.Countdowns
import studio.sculk.presentation.TimerDisplay
import studio.sculk.presentation.TimerViewer
import studio.sculk.presentation.WarmupCancel
import studio.sculk.presentation.WarmupResult
import studio.sculk.text.Text
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration

/**
 * A [Countdowns] for tests without a server. Warmups and countdowns keep the timing of the real one,
 * tick for tick, so a test drives them with `FakeExecutor.tick` from inside a scope on that executor.
 * Players are only identified, never read: the test moves, damages and removes them with [move],
 * [damage], [attack] and [quit], or removes one from the executor, and reads back what was [shown].
 * Thread-safe.
 */
@SculkExperimental
public class FakeCountdowns(private val text: Text = Text.DEFAULT) : Countdowns {
    /** One redraw for [player]: [seconds] left, [text] being the display's main line, rendered. */
    @SculkExperimental
    public class Shown(public val player: UUID, public val seconds: Int, public val text: Component, public val display: TimerDisplay)

    private val engine = CountdownEngine()
    private val spots = ConcurrentHashMap<UUID, AtomicInteger>()
    private val all = CopyOnWriteArrayList<Shown>()
    private val heard = CopyOnWriteArrayList<Pair<UUID, Sound>>()
    private val showing = ConcurrentHashMap.newKeySet<Viewer>()

    /** Every redraw, in order. */
    public val shown: List<Shown> get() = all.toList()

    /** Every sound played, in order, with the player who heard it. */
    public val sounds: List<Pair<UUID, Sound>> get() = heard.toList()

    /** Whether [player] has a display up that a warmup or countdown has not taken down yet. */
    public fun isShowing(player: Player): Boolean = showing.any { it.player.uniqueId == player.uniqueId }

    /** Whether a warmup is running for [player]. */
    public fun isWarmingUp(player: Player): Boolean = engine.isWarmingUp(player.uniqueId)

    /** Steps [player] into another block, which a warmup that cancels on [WarmupCancel.MOVE] notices at its next tick. */
    public fun move(player: Player) {
        spots.computeIfAbsent(player.uniqueId) { AtomicInteger() }.incrementAndGet()
    }

    /** Hurts [player], as a damage event that was not cancelled. */
    public fun damage(player: Player): Unit = engine.interrupt(player.uniqueId, WarmupCancel.DAMAGE)

    /** Has [player] hit something, as a damage event they caused. */
    public fun attack(player: Player): Unit = engine.interrupt(player.uniqueId, WarmupCancel.ATTACK)

    /**
     * Ends [player]'s warmup as their leaving would. Removing their entity from the `FakeExecutor`
     * does the same through the execution layer, as a server does.
     */
    public fun quit(player: Player): Unit = engine.interrupt(player.uniqueId, WarmupCancel.QUIT)

    override suspend fun warmup(
        player: Player,
        duration: Duration,
        cancelOn: Set<WarmupCancel>,
        show: TimerDisplay,
        scope: SculkScope?,
    ): WarmupResult = engine.warmup(Viewer(player), duration, cancelOn, show, scope)

    override suspend fun countdown(
        duration: Duration,
        show: TimerDisplay,
        sound: Sound?,
        cancelWhen: () -> Boolean,
        scope: SculkScope?,
        audience: () -> Collection<Player>,
    ): CountdownResult = engine.countdown(duration, show, sound, cancelWhen, scope, audience, ::Viewer)

    private inner class Viewer(override val player: Player) : TimerViewer {
        private val id = player.uniqueId

        override val ref: EntityRef = player.ref

        override fun spot(): Any = spots[id]?.get() ?: 0

        override fun draw(display: TimerDisplay, seconds: Int, progress: Float) {
            val line = when (display) {
                TimerDisplay.None -> return
                is TimerDisplay.ActionBar -> display.text
                is TimerDisplay.BossBar -> display.text
                is TimerDisplay.Title -> display.title
            }
            all += Shown(id, seconds, text.render(line, display.values + ("seconds" to seconds)), display)
            showing += this
        }

        override fun sound(sound: Sound) {
            heard += id to sound
        }

        override fun clear(display: TimerDisplay, keepText: Boolean) {
            showing -= this
        }
    }
}
