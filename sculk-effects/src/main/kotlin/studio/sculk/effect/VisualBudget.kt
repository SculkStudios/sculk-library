package studio.sculk.effect

import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkExecutor
import studio.sculk.time.SculkClock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * How many particles one plugin's emitters may send each player: [particlesPerTick] on average, with
 * up to [burstTicks] ticks' worth saved for a large frame after a quiet spell. Every emitter of one
 * `Effects` draws from the same allowance per player, so ten emitters around a spawn share it rather
 * than each sending its own.
 *
 * A frame that does not fit is thinned, never dropped whole while anything is left: the player gets
 * as many of its points as the allowance covers, spread evenly over the shape so its outline stays
 * recognisable. A point costs `ParticleSpec.particlesPerPoint`. The allowance refills with the
 * server's clock at [particlesPerTick] per 50 ms, so a lagging server does not let more through per
 * second. Particles other plugins and Minecraft itself send are not counted.
 */
@SculkExperimental
public class VisualBudget(public val particlesPerTick: Int = DEFAULT_PER_TICK, public val burstTicks: Int = DEFAULT_BURST_TICKS) {
    init {
        require(particlesPerTick >= 1) { "a budget allows at least one particle a tick, not $particlesPerTick" }
        require(burstTicks >= 1) { "a budget saves at least one tick's worth, not $burstTicks" }
    }

    /** The most particles a player can receive in one tick, after a quiet spell. */
    public val capacity: Long get() = particlesPerTick.toLong() * burstTicks

    /** Whether this budget never thins anything. */
    public val isUnlimited: Boolean get() = particlesPerTick == Int.MAX_VALUE

    override fun equals(other: Any?): Boolean =
        other is VisualBudget && other.particlesPerTick == particlesPerTick && other.burstTicks == burstTicks

    override fun hashCode(): Int = particlesPerTick * 31 + burstTicks

    override fun toString(): String =
        if (isUnlimited) "VisualBudget(unlimited)" else "VisualBudget($particlesPerTick a tick, burst $burstTicks)"

    @SculkExperimental
    public companion object {
        public const val DEFAULT_PER_TICK: Int = 256
        public const val DEFAULT_BURST_TICKS: Int = 4

        /** 256 particles a tick per player, up to 1024 at once. */
        public val DEFAULT: VisualBudget = VisualBudget()

        /** No limit: every frame is sent whole. For tests and for servers that cap particles elsewhere. */
        public val UNLIMITED: VisualBudget = VisualBudget(Int.MAX_VALUE, 1)
    }
}

/**
 * Each viewer's remaining allowance under [budget], refilled from [clock]. Thread-safe: on Folia a
 * player's region may change between two frames, so two region threads can draw on one viewer.
 */
internal class BudgetLedger(private val budget: VisualBudget, private val clock: SculkClock) {
    private class Allowance(var particles: Double, var at: Long)

    private val allowances = ConcurrentHashMap<UUID, Allowance>()

    /**
     * How many of [points] points, each costing [perPoint] particles, [viewer] may receive now; those
     * are taken from the allowance.
     */
    fun take(viewer: UUID, points: Int, perPoint: Int): Int {
        if (budget.isUnlimited || points <= 0) return points.coerceAtLeast(0)
        val now = clock.monotonicNanos()
        val allowance = allowances.computeIfAbsent(viewer) { Allowance(budget.capacity.toDouble(), now) }
        synchronized(allowance) {
            allowance.particles = refilled(allowance, now)
            allowance.at = now
            val granted = minOf(points.toLong(), (allowance.particles / perPoint).toLong()).toInt()
            allowance.particles -= granted.toDouble() * perPoint
            return granted
        }
    }

    /** What [viewer] could receive now, in particles. */
    fun remaining(viewer: UUID): Long {
        if (budget.isUnlimited) return Long.MAX_VALUE
        val allowance = allowances[viewer] ?: return budget.capacity
        synchronized(allowance) {
            return refilled(allowance, clock.monotonicNanos()).toLong()
        }
    }

    private fun refilled(allowance: Allowance, now: Long): Double {
        val elapsed = (now - allowance.at).coerceAtLeast(0)
        return minOf(budget.capacity.toDouble(), allowance.particles + elapsed.toDouble() * budget.particlesPerTick / NANOS_PER_TICK)
    }

    fun forget(viewer: UUID) {
        allowances.remove(viewer)
    }

    private companion object {
        const val NANOS_PER_TICK = SculkExecutor.MILLIS_PER_TICK * 1_000_000.0
    }
}
