package studio.sculk.spark

import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.integration.IntegrationLoader

/**
 * Server health as spark measures it (ADR-0040): ticks per second, tick durations and CPU usage, for
 * a status command, a HUD line or backing off heavy work while the server struggles. Get one with
 * [serverMetrics].
 *
 * Every read polls spark's rolling windows: thread-safe, non-blocking and cheap. A proxy has no
 * ticks, so [tps] and [tickDurations] fail there with `SculkFailure.UnsupportedCapability`.
 */
@SculkExperimental
public interface ServerMetrics {
    /** Ticks per second averaged over [window]; 20 on a healthy server. */
    public fun tps(window: TpsWindow = TpsWindow.SECONDS_10): SculkResult<Double>

    /** How long ticks took over [window], in milliseconds. */
    public fun tickDurations(window: TickWindow = TickWindow.SECONDS_10): SculkResult<TickDurations>

    /** The share of CPU this process used over [window], from 0 to 1. */
    public fun processCpu(window: CpuWindow = CpuWindow.MINUTES_1): SculkResult<Double>

    /** The share of CPU the whole machine used over [window], from 0 to 1. */
    public fun systemCpu(window: CpuWindow = CpuWindow.MINUTES_1): SculkResult<Double>
}

/** Tick durations over one window, in milliseconds. Immutable. */
@SculkExperimental
public class TickDurations(public val mean: Double, public val median: Double, public val percentile95: Double, public val max: Double) {
    override fun equals(other: Any?): Boolean =
        other is TickDurations && other.mean == mean && other.median == median && other.percentile95 == percentile95 && other.max == max

    override fun hashCode(): Int = listOf(mean, median, percentile95, max).hashCode()

    override fun toString(): String = "TickDurations(mean=$mean, median=$median, p95=$percentile95, max=$max)"
}

/** The windows spark keeps ticks per second over. */
@SculkExperimental
public enum class TpsWindow { SECONDS_5, SECONDS_10, MINUTES_1, MINUTES_5, MINUTES_15 }

/** The windows spark keeps tick durations over. */
@SculkExperimental
public enum class TickWindow { SECONDS_10, MINUTES_1, MINUTES_5 }

/** The windows spark keeps CPU usage over. */
@SculkExperimental
public enum class CpuWindow { SECONDS_10, MINUTES_1, MINUTES_15 }

/**
 * spark's metrics, when spark is running: bundled with Paper, or installed as a plugin on Folia,
 * Canvas or Velocity. Otherwise a `SculkFailure.MissingIntegration`.
 */
@SculkExperimental
public fun serverMetrics(): SculkResult<ServerMetrics> = IntegrationLoader.load(
    integration = "spark",
    probe = "me.lucko.spark.api.SparkProvider",
    anchor = ServerMetrics::class.java,
    adapter = "SparkAdapter",
    type = ServerMetrics::class.java,
)
