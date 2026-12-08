package studio.sculk.spark.testing

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.spark.CpuWindow
import studio.sculk.spark.ServerMetrics
import studio.sculk.spark.TickDurations
import studio.sculk.spark.TickWindow
import studio.sculk.spark.TpsWindow

/**
 * A [ServerMetrics] for tests, answering whatever a test sets, the same in every window. With
 * [ticks] false it answers as a proxy does. Thread-safe: values are volatile.
 */
@SculkExperimental
public class FakeServerMetrics(private val ticks: Boolean = true) : ServerMetrics {
    @Volatile public var tps: Double = 20.0

    @Volatile public var tickDurations: TickDurations = TickDurations(5.0, 5.0, 8.0, 12.0)

    @Volatile public var processCpu: Double = 0.1

    @Volatile public var systemCpu: Double = 0.2

    override fun tps(window: TpsWindow): SculkResult<Double> = if (ticks) SculkResult.success(tps) else noTicks()

    override fun tickDurations(window: TickWindow): SculkResult<TickDurations> =
        if (ticks) SculkResult.success(tickDurations) else noTicks()

    override fun processCpu(window: CpuWindow): SculkResult<Double> = SculkResult.success(processCpu)

    override fun systemCpu(window: CpuWindow): SculkResult<Double> = SculkResult.success(systemCpu)

    private fun noTicks() = SculkFailure.UnsupportedCapability("Ticks", "spark reports none on a platform without ticks")
}
