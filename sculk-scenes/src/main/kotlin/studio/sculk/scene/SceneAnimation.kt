package studio.sculk.scene

import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.effect.Easing
import studio.sculk.effect.Loop
import studio.sculk.effect.Track
import kotlin.math.abs
import kotlin.math.floor

/**
 * A node's transform driven by a `sculk-effects` [Track] (ADR-0035), from `Scene.animate`. While it
 * runs it owns the node's transform: spec updates still change everything else. Closing it, or a later
 * animation of the same node, ends it, and the node slides back to its spec transform. Closing twice
 * does nothing.
 */
@SculkExperimental
public interface SceneAnimation : SculkHandle {
    public val node: String
    public val track: Track<Transform>

    /**
     * False once closed, replaced, its node left the spec or the scene closed. A `Loop.ONCE` track that
     * reached its end still runs: it holds the last value until closed.
     */
    public val isRunning: Boolean
}

/** One write of an animation: show [value], sliding there over [ticks]; zero snaps. */
internal data class AnimationMove(val value: Transform, val ticks: Int)

/**
 * When and what an animation writes. Each write lets the client interpolate to the next point:
 * a whole segment at once when it is linear and the track blends as the client does
 * ([Transform.INTERPOLATOR]), otherwise every [step] ticks. Pure, so it is tested without a server.
 */
internal class AnimationPlan(private val track: Track<Transform>, private val step: Int) {
    private val duration = track.durationTicks.toLong()
    private val clientBlends = track.interpolator === Transform.INTERPOLATOR

    // A repeating track that ends elsewhere than it starts jumps back at every wrap.
    private val wrapJumps = track.loop == Loop.REPEAT && track.keyframes.first().value != track.keyframes.last().value

    init {
        require(step >= 1) { "an animation writes at most once a tick, so a step is at least 1, not $step" }
    }

    /** The write due at [tick], counted from the start, or null once a `Loop.ONCE` track has ended. */
    fun next(tick: Long): AnimationMove? {
        if (duration == 0L) return if (tick == 0L) AnimationMove(track.sample(0L), 0) else null
        if (track.loop == Loop.ONCE && tick >= duration) return null
        if (wrapJumps && tick > 0 && tick % duration == 0L) return AnimationMove(track.keyframes.first().value, 0)
        val boundary = nextBoundary(tick)
        val target = if (clientBlends && linear(tick, boundary)) boundary else minOf(tick + step, boundary)
        val value = if (target == boundary) arriving(boundary) else track.sample(target)
        return AnimationMove(value, (target - tick).toInt())
    }

    /** The first keyframe crossing after [tick], in ticks from the start. */
    private fun nextBoundary(tick: Long): Long {
        val ticks = track.keyframes.map { it.tick.toLong() }
        return when (track.loop) {
            Loop.ONCE -> ticks.first { it > tick }

            Loop.REPEAT -> {
                val base = Math.floorDiv(tick, duration) * duration
                (ticks.map { base + it } + (base + duration + ticks.first())).first { it > tick }
            }

            Loop.PING_PONG -> {
                val base = Math.floorDiv(tick, 2 * duration) * 2 * duration
                (ticks.map { base + it } + ticks.map { base + 2 * duration - it } + (base + 2 * duration + ticks.first()))
                    .filter { it > tick }
                    .min()
            }
        }
    }

    // Every boundary is a keyframe, exactly; found from a hair before, which on a repeating track is not yet the next pass.
    private fun arriving(boundary: Long): Transform {
        val at = local(boundary - EDGE)
        return track.keyframes.minBy { abs(it.tick - at) }.value
    }

    /** Whether the track moves linearly between [from] and [to], which lie in one segment. */
    private fun linear(from: Long, to: Long): Boolean {
        val middle = local((from + to) / 2.0)
        val arriving = track.keyframes.firstOrNull { it.tick > middle } ?: return true
        // Before the first keyframe the track holds still, which any blend shows alike.
        return arriving === track.keyframes.first() || arriving.easing === Easing.LINEAR
    }

    private fun local(tick: Double): Double = when (track.loop) {
        Loop.ONCE -> tick.coerceIn(0.0, duration.toDouble())

        Loop.REPEAT -> tick - floor(tick / duration) * duration

        Loop.PING_PONG -> {
            val period = 2.0 * duration
            val within = tick - floor(tick / period) * period
            if (within > duration) period - within else within
        }
    }

    private companion object {
        const val EDGE = 1e-6
    }
}
