package studio.sculk.spark

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow
import studio.sculk.spark.testing.FakeServerMetrics

class ServerMetricsTest {
    @Test
    fun `without spark the integration is reported missing`() {
        assertInstanceOf(SculkFailure.MissingIntegration::class.java, serverMetrics())
    }

    @Test
    fun `the fake answers what the test sets`() {
        val metrics = FakeServerMetrics()
        metrics.tps = 17.5
        assertEquals(17.5, metrics.tps(TpsWindow.MINUTES_1).getOrThrow())
        assertEquals(12.0, metrics.tickDurations().getOrThrow().max)
    }

    @Test
    fun `a platform without ticks has no tick metrics but still has CPU`() {
        val proxy = FakeServerMetrics(ticks = false)
        assertInstanceOf(SculkFailure.UnsupportedCapability::class.java, proxy.tps())
        assertInstanceOf(SculkFailure.UnsupportedCapability::class.java, proxy.tickDurations())
        assertEquals(0.1, proxy.processCpu().getOrThrow())
    }

    @Test
    fun `every window names one of spark's windows`() {
        // spark's enum constants share these names; the adapter maps by name.
        assertEquals(listOf("SECONDS_5", "SECONDS_10", "MINUTES_1", "MINUTES_5", "MINUTES_15"), TpsWindow.entries.map { it.name })
        assertEquals(listOf("SECONDS_10", "MINUTES_1", "MINUTES_5"), TickWindow.entries.map { it.name })
        assertEquals(listOf("SECONDS_10", "MINUTES_1", "MINUTES_15"), CpuWindow.entries.map { it.name })
    }
}
