package studio.sculk.execution

import studio.sculk.annotation.SculkExperimental
import kotlin.time.Duration

/**
 * This span in server ticks of [SculkExecutor.MILLIS_PER_TICK], rounded up, and at least one, as
 * every Sculk delay is: `1.seconds` is 20, `120.milliseconds` is 3 and zero is 1. Spans longer than
 * [Int.MAX_VALUE] ticks are capped there. Throws [IllegalArgumentException] for an infinite span.
 */
@SculkExperimental
public fun Duration.toTicks(): Int = ticksOf(this)

internal fun ticksOf(span: Duration): Int {
    require(span.isFinite()) { "A span of ticks is finite, but was $span." }
    if (!span.isPositive()) return 1
    return Math.ceilDiv(span.inWholeNanoseconds, NANOS_PER_TICK).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
}

private const val NANOS_PER_TICK = SculkExecutor.MILLIS_PER_TICK * 1_000_000L
