package studio.sculk.game.paper

import org.bukkit.entity.Player
import studio.sculk.game.CountdownFrame
import studio.sculk.presentation.BarViewers
import studio.sculk.presentation.BossBars
import studio.sculk.presentation.SharedBossBar
import java.util.concurrent.ConcurrentHashMap

/**
 * The boss bar of each game's countdown: one shared bar per game, shown to the players [add]ed. A
 * shared bar serialises its changes and its viewers, which Folia needs: frames come from whichever
 * thread changed the game, while each player is shown and hidden on their own thread.
 */
internal class CountdownBars(private val display: CountdownDisplay, bossBars: () -> BossBars) {
    private val bossBars by lazy(bossBars)
    private val bars = ConcurrentHashMap<Any, SharedBossBar>()

    /** Draws [frame] of [game]'s countdown, opening its bar for [viewers] on the first frame. Called under the game's lock. */
    fun show(game: Any, frame: CountdownFrame, values: Map<String, Any>, viewers: () -> List<Player>) {
        val template = if (frame.paused) display.paused else display.running
        val color = if (frame.paused) display.bossBarPausedColor else display.bossBarColor
        val existing = bars[game]
        if (existing != null) {
            existing.title(template, values)
            existing.progress(frame.progress)
            existing.color(color)
            return
        }
        val bar = bossBars.show(template, BarViewers.Chosen, frame.progress, color, values = values)
        bars[game] = bar
        viewers().forEach(bar::add)
    }

    fun add(game: Any, player: Player) {
        bars[game]?.add(player)
    }

    fun remove(game: Any, player: Player) {
        bars[game]?.remove(player)
    }

    /** Takes [game]'s bar down for everyone. */
    fun end(game: Any) {
        bars.remove(game)?.close()
    }
}
