package studio.sculk.itest.macro

import com.destroystokyo.paper.event.server.ServerTickEndEvent
import org.bukkit.Location
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.plugin.Plugin
import kotlin.math.ceil

/** Tick durations in milliseconds over a measured window, and their summary. */
class TickSample(val millis: DoubleArray) {
    private val sorted = millis.sortedArray()

    val ticks: Int get() = millis.size
    val mean: Double get() = millis.average()

    fun percentile(p: Double): Double = sorted[(ceil(p / 100 * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)]

    val max: Double get() = sorted.last()

    override fun toString(): String =
        "mean %.2f ms, p50 %.2f, p95 %.2f, p99 %.2f, max %.2f over %d ticks".format(mean, percentile(50.0), percentile(95.0), percentile(99.0), max, ticks)
}

/** Records how long each tick of the region the viewers stand in took, between [start] and [stop]. */
interface TickTimes {
    fun start()

    /** Blocks until the window's ticks are read; call from a thread that may wait. */
    fun stop(): TickSample
}

/** Paper reports each full server tick's duration in [ServerTickEndEvent]. */
class PaperTickTimes(plugin: Plugin) :
    TickTimes,
    Listener {
    private val recorded = ArrayList<Double>()

    @Volatile private var recording = false

    init {
        plugin.server.pluginManager.registerEvents(this, plugin)
    }

    @EventHandler(priority = EventPriority.MONITOR)
    fun onTickEnd(event: ServerTickEndEvent) {
        if (recording) synchronized(recorded) { recorded += event.tickDuration }
    }

    override fun start() {
        synchronized(recorded) { recorded.clear() }
        recording = true
    }

    override fun stop(): TickSample {
        recording = false
        return synchronized(recorded) { TickSample(recorded.toDoubleArray()) }
    }
}

/**
 * Folia has no tick event; its scheduler keeps each region's tick times, which `/tps` reads. They
 * are not API, so they are read by reflection from a task on the region at [at]: every 15 seconds,
 * the 15-second report's per-tick times, which together cover a window of whole 15-second steps.
 */
class FoliaTickTimes(private val plugin: Plugin, private val at: Location) : TickTimes {
    private val windows = ArrayList<LongArray>()

    @Volatile private var task: io.papermc.paper.threadedregions.scheduler.ScheduledTask? = null

    @Volatile private var started = 0L

    override fun start() {
        synchronized(windows) { windows.clear() }
        started = System.nanoTime()
        task = plugin.server.regionScheduler.runAtFixedRate(plugin, at, { _ -> read()?.let { synchronized(windows) { windows += it } } }, WINDOW_TICKS, WINDOW_TICKS)
    }

    // The window is a whole number of reports: it ends once the report covering its last 15 seconds is in.
    override fun stop(): TickSample {
        val expected = ((System.nanoTime() - started) / WINDOW_NANOS).toInt().coerceAtLeast(1)
        val deadline = System.nanoTime() + WINDOW_NANOS
        while (synchronized(windows) { windows.size } < expected && System.nanoTime() < deadline) Thread.sleep(100)
        task?.cancel()
        val nanos = synchronized(windows) { windows.take(expected).flatMap { it.asList() } }
        return TickSample(DoubleArray(nanos.size) { nanos[it] / 1_000_000.0 })
    }

    private fun read(): LongArray? {
        val loader = plugin.server.javaClass.classLoader
        val scheduler = Class.forName("io.papermc.paper.threadedregions.TickRegionScheduler", true, loader)
        val region = scheduler.getMethod("getCurrentRegion").invoke(null) ?: return null
        val data = region.javaClass.getMethod("getData").invoke(region)
        val handle = data.javaClass.getMethod("getRegionSchedulingHandle").invoke(data)
        val report = handle.javaClass.getMethod("getTickReport15s", Long::class.javaPrimitiveType).invoke(handle, System.nanoTime())
        val perTick = report.javaClass.getMethod("timePerTickData").invoke(report)
        return perTick.javaClass.getMethod("rawData").invoke(perTick) as LongArray
    }

    private companion object {
        const val WINDOW_TICKS = 300L
        const val WINDOW_NANOS = 15_000_000_000L
    }
}
