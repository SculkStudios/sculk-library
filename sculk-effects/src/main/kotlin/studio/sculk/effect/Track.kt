package studio.sculk.effect

import studio.sculk.annotation.SculkExperimental
import kotlin.math.floor

/**
 * Blends two values of [T]: a `fraction` of 0 is `from`, 1 is `to`. A fraction outside 0 to 1 comes from
 * an overshooting easing and should carry on past the nearer value. Must be pure, like [Easing].
 */
@SculkExperimental
public fun interface Interpolator<T> {
    /** The value [fraction] of the way from [from] to [to]. */
    public fun interpolate(from: T, to: T, fraction: Double): T

    @SculkExperimental
    public companion object {
        public val DOUBLE: Interpolator<Double> = Interpolator { from, to, f -> from + (to - from) * f }

        public val FLOAT: Interpolator<Float> = Interpolator { from, to, f -> (from + (to - from) * f).toFloat() }

        /** Along the straight line between two points. */
        public val VEC3: Interpolator<Vec3d> = Interpolator { from, to, f -> from.plus(to.minus(from).times(f)) }

        /** Along the shorter arc between two rotations, at constant angular speed. */
        public val ROTATION: Interpolator<Rotation3d> = Interpolator { from, to, f -> from.slerp(to, f) }

        /** Offset and scale along straight lines, rotation along the shorter arc. */
        public val TRANSFORM: Interpolator<Transform3d> = Interpolator { from, to, f ->
            Transform3d(
                VEC3.interpolate(from.offset, to.offset, f),
                from.rotation.slerp(to.rotation, f),
                VEC3.interpolate(from.scale, to.scale, f),
            )
        }

        /**
         * Colours packed as `0xAARRGGBB`, each channel blended on its own and kept within 0 to 255, so
         * a red to blue track passes through purple. Bukkit's `Color.fromARGB` unpacks the result.
         */
        public val ARGB: Interpolator<Int> = Interpolator { from, to, f ->
            (0 until 4).fold(0) { packed, channel ->
                val shift = 24 - channel * 8
                val a = (from ushr shift) and 0xFF
                val b = (to ushr shift) and 0xFF
                val blended = Math.round(a + (b - a) * f).toInt().coerceIn(0, 255)
                packed or (blended shl shift)
            }
        }

        private val HOLD: Interpolator<Any?> = Interpolator { from, to, f -> if (f >= 1.0) to else from }

        /** Keeps the earlier value until the later one is reached, for values that cannot blend. One shared instance. */
        public fun <T> hold(): Interpolator<T> {
            // HOLD only returns one of its two arguments, so it serves any T.
            @Suppress("UNCHECKED_CAST")
            return HOLD as Interpolator<T>
        }
    }
}

/**
 * A value a track reaches at [tick], ticks counted from the start of the animation. [easing] shapes
 * how the track arrives here from the keyframe before; it is unused on the first keyframe.
 */
@SculkExperimental
public data class Keyframe<out T>(public val tick: Int, public val value: T, public val easing: Easing = Easing.LINEAR) {
    init {
        require(tick >= 0) { "a keyframe is at tick zero or later, not $tick" }
    }
}

/** What a track does after its last keyframe. */
@SculkExperimental
public enum class Loop {
    /** Holds the last value. */
    ONCE,

    /** Starts again from the first keyframe, every [Track.durationTicks]. */
    REPEAT,

    /** Plays backwards to the start, then forwards again: the reverse of each easing on the way back. */
    PING_PONG,
}

/**
 * A value that changes over time: keyframes at increasing ticks, blended by [interpolator] with each
 * keyframe's easing, and repeated as [loop] says. Immutable and pure, so one track can drive many
 * emitters on as many threads.
 *
 * Before its first keyframe a track holds the first value; it lasts [durationTicks], the tick of its
 * last keyframe.
 *
 * ```kotlin
 * val bob = track(Interpolator.VEC3) {
 *     loop = Loop.PING_PONG
 *     at(0, Vec3d.ZERO)
 *     at(20, Vec3d(0.0, 0.5, 0.0), Easing.IN_OUT_SINE)
 * }
 * bob.sample(10) // halfway up
 * ```
 */
@SculkExperimental
public class Track<T> private constructor(keyframes: List<Keyframe<T>>, public val interpolator: Interpolator<T>, public val loop: Loop) {
    public val keyframes: List<Keyframe<T>> = keyframes.toList()

    init {
        require(this.keyframes.isNotEmpty()) { "a track has at least one keyframe" }
        this.keyframes.zipWithNext().forEach { (a, b) ->
            require(b.tick > a.tick) { "keyframe ticks increase, but tick ${b.tick} follows ${a.tick}" }
        }
    }

    /** The tick of the last keyframe: how long one pass of the track lasts. */
    public val durationTicks: Int get() = keyframes.last().tick

    /** Whether the track always has the same value, so a frame can be computed once and reused. */
    public val isConstant: Boolean get() = keyframes.size == 1

    /** The value at [tick], which may be fractional, negative or past the end. */
    public fun sample(tick: Double): T {
        require(tick.isFinite()) { "a track is sampled at a finite tick, not $tick" }
        val at = local(tick)
        val next = keyframes.indexOfFirst { it.tick > at }
        return when (next) {
            -1 -> keyframes.last().value

            0 -> keyframes.first().value

            else -> {
                val from = keyframes[next - 1]
                val to = keyframes[next]
                val progress = (at - from.tick) / (to.tick - from.tick)
                interpolator.interpolate(from.value, to.value, to.easing.ease(progress.coerceIn(0.0, 1.0)))
            }
        }
    }

    /** The value at whole tick [tick]. */
    public fun sample(tick: Long): T = sample(tick.toDouble())

    private fun local(tick: Double): Double {
        val duration = durationTicks.toDouble()
        if (duration == 0.0) return 0.0
        return when (loop) {
            Loop.ONCE -> tick.coerceIn(0.0, duration)

            Loop.REPEAT -> tick - floor(tick / duration) * duration

            Loop.PING_PONG -> {
                val period = 2 * duration
                val within = tick - floor(tick / period) * period
                if (within > duration) period - within else within
            }
        }
    }

    override fun equals(other: Any?): Boolean =
        other is Track<*> && other.keyframes == keyframes && other.interpolator == interpolator && other.loop == loop

    override fun hashCode(): Int = (keyframes.hashCode() * 31 + interpolator.hashCode()) * 31 + loop.hashCode()

    override fun toString(): String = "Track(${keyframes.size} keyframes over $durationTicks ticks, $loop)"

    @SculkExperimental
    public companion object {
        /** A track that is always [value]. */
        public fun <T> constant(value: T): Track<T> = Track(listOf(Keyframe(0, value)), Interpolator.hold(), Loop.ONCE)

        /** A track of [keyframes] in tick order. Throws [IllegalArgumentException] for none, or for ticks that do not increase. */
        public fun <T> of(interpolator: Interpolator<T>, keyframes: List<Keyframe<T>>, loop: Loop = Loop.ONCE): Track<T> =
            Track(keyframes, interpolator, loop)

        /**
         * One full turn around [axis] every [periodTicks], at least 3, repeating: counter-clockwise
         * looking from the axis tip. Negate the axis to turn the other way.
         */
        public fun spin(periodTicks: Int, axis: Vec3d = Vec3d(0.0, 1.0, 0.0)): Track<Rotation3d> {
            require(periodTicks >= 3) { "a spin lasts at least three ticks, not $periodTicks" }
            // Slerp takes the shorter arc, so a turn is made of three 120-degree keyframes.
            val keyframes = (0..3).map { third ->
                Keyframe(Math.round(periodTicks * third / 3.0).toInt(), Rotation3d.around(axis, 120.0 * third))
            }
            return Track(keyframes, Interpolator.ROTATION, Loop.REPEAT)
        }
    }
}

/** Marks the effect DSLs, so a nested block cannot reach an outer builder by accident. */
@SculkExperimental
@DslMarker
public annotation class EffectDsl

/** Builds a [Track]; see [track]. Keyframes must be added in increasing tick order. */
@SculkExperimental
@EffectDsl
public class TrackBuilder<T> internal constructor() {
    private val keyframes = ArrayList<Keyframe<T>>()

    /** See [Track.loop]. */
    public var loop: Loop = Loop.ONCE

    /** Reaches [value] at [tick], arriving along [easing]. */
    public fun at(tick: Int, value: T, easing: Easing = Easing.LINEAR) {
        keyframes += Keyframe(tick, value, easing)
    }

    internal fun build(interpolator: Interpolator<T>): Track<T> = Track.of(interpolator, keyframes, loop)
}

/** Declares a [Track] blended by [interpolator]. */
@SculkExperimental
public fun <T> track(interpolator: Interpolator<T>, build: TrackBuilder<T>.() -> Unit): Track<T> =
    TrackBuilder<T>().apply(build).build(interpolator)
