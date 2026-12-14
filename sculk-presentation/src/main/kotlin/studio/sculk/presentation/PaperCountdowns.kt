@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.presentation

import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.sound.Sound
import net.kyori.adventure.text.Component
import net.kyori.adventure.title.Title
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.event.EventPriority
import studio.sculk.event.SculkEvents
import studio.sculk.event.listen
import studio.sculk.execution.EntityRef
import studio.sculk.execution.SculkScope
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.ref
import studio.sculk.text.Text
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.toJavaDuration

/** [Countdowns] on a server: damage and attacks reach warmups through MONITOR handlers, so a cancelled hit never counts. */
internal class PaperCountdowns(events: SculkEvents, private val tasks: OwnerTasks, internal val text: Text) : Countdowns {
    private val engine = CountdownEngine()

    init {
        events.listen<EntityDamageEvent>(EventPriority.MONITOR) { event ->
            if (!engine.anyWarmingUp) return@listen
            (event.entity as? Player)?.let { engine.interrupt(it.uniqueId, WarmupCancel.DAMAGE) }
            if (event is EntityDamageByEntityEvent) attacker(event.damager)?.let { engine.interrupt(it, WarmupCancel.ATTACK) }
        }
    }

    override suspend fun warmup(
        player: Player,
        duration: Duration,
        cancelOn: Set<WarmupCancel>,
        show: TimerDisplay,
        scope: SculkScope?,
    ): WarmupResult = engine.warmup(PaperViewer(player, tasks, text), duration, cancelOn, show, scope)

    override suspend fun countdown(
        duration: Duration,
        show: TimerDisplay,
        sound: Sound?,
        cancelWhen: () -> Boolean,
        scope: SculkScope?,
        audience: () -> Collection<Player>,
    ): CountdownResult = engine.countdown(duration, show, sound, cancelWhen, scope, audience) { PaperViewer(it, tasks, text) }

    private fun attacker(damager: Entity): UUID? = when (damager) {
        is Player -> damager.uniqueId
        is Projectile -> (damager.shooter as? Player)?.uniqueId
        else -> null
    }
}

/** Draws on a real player; every change runs on the player's thread, inline when already there. */
private class PaperViewer(override val player: Player, private val tasks: OwnerTasks, private val text: Text) : TimerViewer {
    private data class Spot(val world: UUID?, val x: Int, val y: Int, val z: Int)

    override val ref: EntityRef = player.ref

    // Touched only on the player's thread.
    private var bar: BossBar? = null

    override fun spot(): Any {
        val at = player.location
        return Spot(at.world?.uid, at.blockX, at.blockY, at.blockZ)
    }

    override fun draw(display: TimerDisplay, seconds: Int, progress: Float) {
        val values = text.placeholders(display.values + ("seconds" to seconds))
        when (display) {
            TimerDisplay.None -> Unit

            is TimerDisplay.ActionBar -> {
                val line = text.render(display.text, values)
                tasks.onEntity(player) { player.sendActionBar(line) }
            }

            is TimerDisplay.BossBar -> {
                val title = text.render(display.text, values)
                val fill = progress.coerceIn(0f, 1f)
                tasks.onEntity(player) {
                    val shown = bar
                    if (shown == null) {
                        bar = BossBar.bossBar(title, fill, display.color, display.overlay).also(player::showBossBar)
                    } else {
                        shown.name(title)
                        shown.progress(fill)
                    }
                }
            }

            is TimerDisplay.Title -> {
                val title = Title.title(text.render(display.title, values), text.render(display.subtitle, values), TIMES)
                tasks.onEntity(player) { player.showTitle(title) }
            }
        }
    }

    override fun sound(sound: Sound) {
        tasks.onEntity(player) { player.playSound(sound, Sound.Emitter.self()) }
    }

    override fun clear(display: TimerDisplay, keepText: Boolean) {
        when (display) {
            TimerDisplay.None -> Unit

            is TimerDisplay.ActionBar -> if (!keepText) tasks.onEntity(player) { player.sendActionBar(Component.empty()) }

            is TimerDisplay.BossBar -> tasks.onEntity(player) {
                bar?.let(player::hideBossBar)
                bar = null
            }

            is TimerDisplay.Title -> if (!keepText) tasks.onEntity(player) { player.clearTitle() }
        }
    }

    private companion object {
        // Each second's title stays a little past the next one, so the count never blinks out between them.
        val TIMES: Title.Times =
            Title.Times.times(java.time.Duration.ZERO, 1_100.milliseconds.toJavaDuration(), 250.milliseconds.toJavaDuration())
    }
}
