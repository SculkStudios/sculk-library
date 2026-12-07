package studio.sculk.spark

import me.lucko.spark.api.Spark
import me.lucko.spark.api.SparkProvider
import me.lucko.spark.api.statistic.StatisticWindow
import studio.sculk.SculkFailure
import studio.sculk.SculkResult

/** The [ServerMetrics] over `spark-api`; loaded by name only once spark's classes are present. */
internal class SparkAdapter : ServerMetrics {
    // Throws IllegalStateException until spark has enabled; the loader reports that as missing.
    private val spark: Spark = SparkProvider.get()

    override fun tps(window: TpsWindow): SculkResult<Double> {
        val statistic = spark.tps() ?: return noTicks("Ticks per second")
        return SculkResult.success(statistic.poll(StatisticWindow.TicksPerSecond.valueOf(window.name)))
    }

    override fun tickDurations(window: TickWindow): SculkResult<TickDurations> {
        val statistic = spark.mspt() ?: return noTicks("Tick durations")
        val info = statistic.poll(StatisticWindow.MillisPerTick.valueOf(window.name))
        return SculkResult.success(TickDurations(info.mean(), info.median(), info.percentile95th(), info.max()))
    }

    override fun processCpu(window: CpuWindow): SculkResult<Double> =
        SculkResult.success(spark.cpuProcess().poll(StatisticWindow.CpuUsage.valueOf(window.name)))

    override fun systemCpu(window: CpuWindow): SculkResult<Double> =
        SculkResult.success(spark.cpuSystem().poll(StatisticWindow.CpuUsage.valueOf(window.name)))

    private fun noTicks(what: String) = SculkFailure.UnsupportedCapability(what, "spark reports none on a platform without ticks")
}
