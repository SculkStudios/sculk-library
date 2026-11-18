package studio.sculk.effect

import kotlinx.coroutines.Job
import net.kyori.adventure.sound.Sound
import org.bukkit.Location
import org.bukkit.entity.Player
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.delayTicks
import studio.sculk.paper.ref

/**
 * One emitter: a coroutine on the thread owning its origin draws a frame, waits its period and draws
 * the next, so on Folia and Canvas it follows a moving entity from region to region.
 */
internal class PaperEmitter(
    private val effects: PaperEffects,
    override val spec: EmitterSpec,
    override val origin: Origin,
    override val viewers: Viewers,
) : Emitter {
    @Volatile private var job: Job? = null

    // A still emitter draws the same points every frame; computed once, on first use.
    private val still: List<Vec3d>? = if (spec.isStill) spec.pointsAt(0) else null

    override val isRunning: Boolean get() = job?.isActive == true

    fun start(ended: () -> Unit) {
        val started = effects.scope.launch(effects.dispatcherOf(origin)) {
            var tick = 0L
            val duration = spec.durationTicks
            while (duration == null || tick < duration) {
                effects.locate(origin)?.let { at -> draw(at, tick) }
                delayTicks(spec.periodTicks.toLong())
                tick += spec.periodTicks
            }
        }
        job = started
        started.invokeOnCompletion { ended() }
    }

    override fun close() {
        job?.cancel()
    }

    override fun toString(): String = "Emitter($spec at $origin for $viewers)"

    /** One frame at [at], on the origin's thread. */
    private fun draw(at: Location, tick: Long) {
        val receivers = effects.receivers(at, spec.range, viewers)
        if (receivers.isEmpty()) return
        val world = at.world ?: return
        val particle = spec.particleAt(tick)
        val facing = (origin as? Origin.Following)?.takeIf { it.turnWithEntity }?.let { Rotation3d.facing(at.yaw.toDouble()) }
        val points = (still ?: spec.pointsAt(tick)).let { local -> if (facing == null) local else local.map(facing::apply) }
        val perPoint = particle.particlesPerPoint
        val groups = receivers.groupBy { effects.ledger.take(it.uniqueId, points.size, perPoint) }
        for ((granted, group) in groups) {
            if (granted <= 0) continue
            for (point in thin(points, granted)) {
                world.spawnParticle(
                    particle.particle,
                    group,
                    null,
                    at.x + point.x,
                    at.y + point.y,
                    at.z + point.z,
                    particle.count,
                    particle.spread.x,
                    particle.spread.y,
                    particle.spread.z,
                    particle.speed,
                    particle.bukkitData(),
                    spec.isForced,
                )
            }
        }
    }
}

/** One sound cue: a coroutine on the thread owning its target plays each step at its tick. */
internal class PaperPlayback(private val effects: PaperEffects, override val cue: SoundCue, private val target: Target) : Playback {
    sealed interface Target {
        class ToPlayer(val player: Player) : Target

        class At(val origin: Origin, val viewers: Viewers) : Target
    }

    @Volatile private var job: Job? = null

    override val isRunning: Boolean get() = job?.isActive == true

    fun start() {
        val context = when (target) {
            is Target.ToPlayer -> effects.scope.execution.dispatcher(ExecutionContext.Entity(target.player.ref))
            is Target.At -> effects.dispatcherOf(target.origin)
        }
        job = effects.scope.launch(context) {
            var now = 0
            for (step in cue.steps) {
                if (step.tick > now) delayTicks((step.tick - now).toLong())
                now = step.tick
                play(step)
            }
        }
    }

    override fun close() {
        job?.cancel()
    }

    override fun toString(): String = "Playback($cue)"

    /** One step, on the target's thread. */
    private fun play(step: SoundStep) {
        when (target) {
            is Target.ToPlayer -> target.player.playSound(step.sound, Sound.Emitter.self())

            is Target.At -> {
                val at = effects.locate(target.origin) ?: return
                val listeners = effects.receivers(at, step.audibleRange, target.viewers)
                when (val origin = target.origin) {
                    is Origin.At -> listeners.forEach { it.playSound(step.sound, at.x, at.y, at.z) }
                    is Origin.Following -> listeners.forEach { it.playSound(step.sound, origin.entity) }
                }
            }
        }
    }
}
