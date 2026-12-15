@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation.testing

import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.execution.toTicks
import studio.sculk.presentation.ActionBarLane
import studio.sculk.presentation.ActionBars
import studio.sculk.text.Text
import java.util.UUID
import kotlin.time.Duration

/**
 * An [ActionBars] for tests without a server: messages stack by priority over a HUD's line exactly as
 * on a server, through the same lane. It keeps its own clock in ticks, which [advance] moves to end
 * messages; [hud] stands in for a HUD layout's action bar, and [showing] and [sent] read back what the
 * player sees and was sent. Templates render with [text] and their values; a fake has no placeholder
 * registry. Thread-safe.
 *
 * ```kotlin
 * val bars = FakeActionBars()
 * bars.hud(steve, Component.text("Coins: 10"))
 * bars.show(steve, "+1 vote", 2.seconds)
 * bars.advance(40)
 * assertEquals(Component.text("Coins: 10"), bars.showing(steve))
 * ```
 */
@SculkExperimental
public class FakeActionBars(private val text: Text = Text.DEFAULT) : ActionBars {
    private class Timed(val player: UUID, val hold: ActionBarLane.Hold, val endsAt: Long)

    private val lock = Any()
    private val lanes = HashMap<UUID, ActionBarLane>()
    private val history = HashMap<UUID, MutableList<Component>>()
    private val timed = ArrayList<Timed>()
    private var now = 0L

    /** The ticks the clock has advanced. */
    public val ticks: Long get() = synchronized(lock) { now }

    /** What [player]'s action bar shows now; null when it is empty. */
    public fun showing(player: Player): Component? = synchronized(lock) { lanes[player.uniqueId]?.showing }

    /** Every action bar sent to [player], oldest first, an empty component for a cleared bar. */
    public fun sent(player: Player): List<Component> = synchronized(lock) { history[player.uniqueId]?.toList().orEmpty() }

    /** Sets the line a HUD layout would show [player] now; null when it shows none. */
    public fun hud(player: Player, line: Component?) {
        synchronized(lock) { lane(player.uniqueId).hud(line) }
    }

    /**
     * Moves the clock on by [ticks], ending the messages whose time ran out on the way, in order, each at its own
     * tick, so a queued message that starts when another ends runs its full duration from there.
     */
    public fun advance(ticks: Int) {
        require(ticks >= 0) { "the clock only moves forward" }
        synchronized(lock) {
            val target = now + ticks
            while (true) {
                val next = timed.minByOrNull { it.endsAt }?.takeIf { it.endsAt <= target } ?: break
                now = next.endsAt
                timed.remove(next)
                lane(next.player).release(next.hold, redraw = true)
            }
            now = target
        }
    }

    /** Ends every message [player] has, queued ones included, and forgets their bar, as leaving the server does. */
    public fun quit(player: Player) {
        synchronized(lock) {
            lanes.remove(player.uniqueId)?.drop()
            timed.removeAll { it.player == player.uniqueId }
        }
    }

    override fun show(
        player: Player,
        template: String,
        duration: Duration,
        priority: Int,
        values: Map<String, Any?>,
        scope: SculkScope?,
    ): SculkHandle {
        val id = player.uniqueId
        val hold = ActionBarLane.Hold(priority, text.render(template, text.placeholders(values)))
        val entry = synchronized(lock) {
            lane(id).hold(hold)
            Timed(id, hold, now + duration.toTicks().coerceAtLeast(1)).also { timed += it }
        }
        val handle = SculkHandle.once {
            synchronized(lock) {
                timed.remove(entry)
                lanes[id]?.release(hold, redraw = true)
            }
        }
        return scope?.resources?.ownedHandle(handle::close) ?: handle
    }

    override fun queue(
        player: Player,
        template: String,
        duration: Duration,
        priority: Int,
        values: Map<String, Any?>,
        scope: SculkScope?,
    ): SculkHandle {
        val id = player.uniqueId
        val ticks = duration.toTicks().coerceAtLeast(1)
        val hold = ActionBarLane.Hold(priority, text.render(template, text.placeholders(values)))
        val handle = SculkHandle.once {
            synchronized(lock) {
                timed.removeAll { it.hold === hold }
                lanes[id]?.release(hold, redraw = true)
            }
        }
        synchronized(lock) { lane(id).queue(hold, dropped = {}) { timed += Timed(id, hold, now + ticks) } }
        return scope?.resources?.ownedHandle(handle::close) ?: handle
    }

    private fun lane(id: UUID): ActionBarLane = lanes.getOrPut(id) {
        ActionBarLane { sent -> history.getOrPut(id) { ArrayList() } += sent }
    }
}
