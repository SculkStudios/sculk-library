package studio.sculk.effect

import studio.sculk.annotation.SculkExperimental
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/**
 * How a value travels between two keyframes: maps progress `t`, from 0 at the first keyframe to 1
 * at the next, to how far the value has gone. Every built-in curve starts at 0 and ends at 1; the
 * back and elastic curves overshoot in between, which interpolators carry past either value.
 *
 * Implement it for a curve of your own; it is called with `t` in 0 to 1 only, must return a finite
 * number, and must be pure, since emitters on different region threads sample it at once.
 */
@SculkExperimental
public fun interface Easing {
    /** How far the value has gone at progress [t], 0 at the start and 1 at the end. */
    public fun ease(t: Double): Double

    @SculkExperimental
    public companion object {
        /** Constant speed. */
        public val LINEAR: Easing = named("linear") { it }

        /** Holds the earlier value until the later keyframe's tick, then jumps. */
        public val STEP: Easing = named("step") { if (it >= 1.0) 1.0 else 0.0 }

        public val IN_QUAD: Easing = named("in-quad") { it * it }
        public val OUT_QUAD: Easing = named("out-quad") { 1 - (1 - it) * (1 - it) }
        public val IN_OUT_QUAD: Easing = named("in-out-quad") { if (it < 0.5) 2 * it * it else 1 - (-2 * it + 2).pow(2) / 2 }

        public val IN_CUBIC: Easing = named("in-cubic") { it * it * it }
        public val OUT_CUBIC: Easing = named("out-cubic") { 1 - (1 - it).pow(3) }
        public val IN_OUT_CUBIC: Easing = named("in-out-cubic") { if (it < 0.5) 4 * it * it * it else 1 - (-2 * it + 2).pow(3) / 2 }

        public val IN_SINE: Easing = named("in-sine") { 1 - cos(it * PI / 2) }
        public val OUT_SINE: Easing = named("out-sine") { sin(it * PI / 2) }
        public val IN_OUT_SINE: Easing = named("in-out-sine") { -(cos(PI * it) - 1) / 2 }

        public val IN_EXPO: Easing = named("in-expo") { if (it <= 0.0) 0.0 else 2.0.pow(10 * it - 10) }
        public val OUT_EXPO: Easing = named("out-expo") { if (it >= 1.0) 1.0 else 1 - 2.0.pow(-10 * it) }
        public val IN_OUT_EXPO: Easing = named("in-out-expo") {
            when {
                it <= 0.0 -> 0.0
                it >= 1.0 -> 1.0
                it < 0.5 -> 2.0.pow(20 * it - 10) / 2
                else -> (2 - 2.0.pow(-20 * it + 10)) / 2
            }
        }

        /** Pulls back a little before setting off. */
        public val IN_BACK: Easing = named("in-back") { BACK_RISE * it * it * it - BACK * it * it }

        /** Overshoots the target a little and settles back. */
        public val OUT_BACK: Easing = named("out-back") { 1 + BACK_RISE * (it - 1).pow(3) + BACK * (it - 1).pow(2) }

        public val IN_OUT_BACK: Easing = named("in-out-back") {
            if (it < 0.5) {
                (2 * it).pow(2) * ((BACK_IN_OUT + 1) * 2 * it - BACK_IN_OUT) / 2
            } else {
                ((2 * it - 2).pow(2) * ((BACK_IN_OUT + 1) * (it * 2 - 2) + BACK_IN_OUT) + 2) / 2
            }
        }

        /** Arrives like a dropped ball, bouncing to rest. */
        public val OUT_BOUNCE: Easing = named("out-bounce", ::bounce)
        public val IN_BOUNCE: Easing = named("in-bounce") { 1 - bounce(1 - it) }

        /** Overshoots and springs back and forth before resting on the target. */
        public val OUT_ELASTIC: Easing = named("out-elastic") {
            when {
                it <= 0.0 -> 0.0
                it >= 1.0 -> 1.0
                else -> 2.0.pow(-10 * it) * sin((it * 10 - 0.75) * ELASTIC) + 1
            }
        }

        /** [count] equal jumps instead of a slide, the last one landing on the later keyframe. */
        public fun steps(count: Int): Easing {
            require(count >= 1) { "a stepped easing has at least one step, not $count" }
            return named("steps($count)") { if (it >= 1.0) 1.0 else floor(it * count) / count }
        }

        /**
         * The CSS `cubic-bezier(x1, y1, x2, y2)` curve from (0, 0) to (1, 1). [x1] and [x2] lie in 0
         * to 1 so that time only moves forward; [y1] and [y2] may leave it, which overshoots.
         */
        public fun cubicBezier(x1: Double, y1: Double, x2: Double, y2: Double): Easing {
            require(x1 in 0.0..1.0 && x2 in 0.0..1.0) { "a cubic Bézier keeps x1 and x2 in 0 to 1, not $x1 and $x2" }
            require(y1.isFinite() && y2.isFinite()) { "a cubic Bézier has finite y1 and y2, not $y1 and $y2" }
            return named("cubic-bezier($x1, $y1, $x2, $y2)") { t -> bezier(y1, y2, solveBezierX(x1, x2, t)) }
        }

        private const val BACK = 1.70158
        private const val BACK_RISE = BACK + 1
        private const val BACK_IN_OUT = BACK * 1.525
        private const val ELASTIC = 2 * PI / 3

        private fun named(name: String, curve: (Double) -> Double): Easing = object : Easing {
            override fun ease(t: Double): Double = curve(t)

            override fun toString(): String = "Easing.$name"
        }

        private fun bounce(t: Double): Double {
            val n = 7.5625
            val d = 2.75
            return when {
                t < 1 / d -> n * t * t
                t < 2 / d -> (t - 1.5 / d).let { n * it * it + 0.75 }
                t < 2.5 / d -> (t - 2.25 / d).let { n * it * it + 0.9375 }
                else -> (t - 2.625 / d).let { n * it * it + 0.984375 }
            }
        }

        private fun bezier(p1: Double, p2: Double, s: Double): Double {
            val inverse = 1 - s
            return 3 * inverse * inverse * s * p1 + 3 * inverse * s * s * p2 + s * s * s
        }

        // x(s) is monotonic for x1 and x2 in 0..1, so Newton steps converge from s = t, and bisection
        // finishes the cases where the slope is too flat for them.
        private fun solveBezierX(x1: Double, x2: Double, t: Double): Double {
            var s = t
            var steps = 0
            while (steps++ < NEWTON_STEPS) {
                val error = bezier(x1, x2, s) - t
                if (abs(error) < PRECISION) return s
                val inverse = 1 - s
                val slope = 3 * inverse * inverse * x1 + 6 * inverse * s * (x2 - x1) + 3 * s * s * (1 - x2)
                if (abs(slope) < 1e-6) break
                s = (s - error / slope).coerceIn(0.0, 1.0)
            }
            var low = 0.0
            var high = 1.0
            s = t
            steps = 0
            while (steps++ < BISECTION_STEPS) {
                val x = bezier(x1, x2, s)
                if (abs(x - t) < PRECISION) return s
                if (x < t) low = s else high = s
                s = (low + high) / 2
            }
            return s
        }

        private const val NEWTON_STEPS = 8
        private const val BISECTION_STEPS = 50
        private const val PRECISION = 1e-7
    }
}
