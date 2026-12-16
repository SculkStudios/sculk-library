package studio.sculk.gradle

import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.io.File
import java.util.Locale

/** One JMH result: the benchmark with its parameters, its time per operation and the bytes it allocated per operation. */
internal data class BenchmarkScore(val name: String, val time: Double, val unit: String, val bytes: Double?)

internal fun readJmhResults(file: File): Map<String, BenchmarkScore> {
    val results = JsonSlurper().parse(file) as? List<*> ?: throw GradleException("$file is not a JMH JSON result list.")
    return results.associate { node ->
        val result = node as Map<*, *>
        val params = (result["params"] as? Map<*, *>).orEmpty().entries.sortedBy { it.key.toString() }
        val name = result["benchmark"].toString().substringAfter("studio.sculk.bench.") +
            params.joinToString("") { (key, value) -> " $key=$value" }
        val primary = result["primaryMetric"] as Map<*, *>
        val secondary = (result["secondaryMetrics"] as? Map<*, *>).orEmpty()
        // JMH names the normalised allocation rate with a leading middle dot.
        val bytes = secondary.entries.firstOrNull { it.key.toString().endsWith("gc.alloc.rate.norm") }?.value as? Map<*, *>
        name to BenchmarkScore(
            name,
            (primary["score"] as Number).toDouble(),
            primary["scoreUnit"].toString(),
            (bytes?.get("score") as? Number)?.toDouble(),
        )
    }
}

/**
 * Compares a JMH run with a committed baseline and fails when a benchmark in both got slower, or
 * allocates more per operation, by more than [threshold]. A baseline is only comparable with a run on
 * the same machine and JDK; the CI workflow records its own.
 */
abstract class CompareBenchmarks : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val results: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val baseline: RegularFileProperty

    /** The largest accepted growth, as a fraction: 0.2 is 20%. */
    @get:Input
    abstract val threshold: Property<Double>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun compare() {
        val now = readJmhResults(results.get().asFile)
        val before = readJmhResults(baseline.get().asFile)
        val limit = threshold.get()
        val lines = mutableListOf("| Benchmark | Baseline | Now | Change | Baseline B/op | Now B/op | Verdict |", "| --- | --- | --- | --- | --- | --- | --- |")
        val failures = mutableListOf<String>()
        var unmatched = 0
        var changedUnits = 0
        now.values.sortedBy { it.name }.forEach { run ->
            val base = before[run.name]
            if (base == null || base.unit != run.unit) {
                if (base == null) unmatched++ else changedUnits++
                lines += "| ${run.name} | — | ${fmt(run.time)} ${run.unit} | new | — | ${run.bytes?.let(::fmt) ?: "—"} | no baseline |"
                return@forEach
            }
            val change = run.time / base.time - 1
            // Allocation is near deterministic, but a few bytes of padding or a lambda come and go between JDKs.
            val grewBytes = run.bytes != null && base.bytes != null && run.bytes > base.bytes * (1 + limit) && run.bytes - base.bytes > MIN_BYTES
            val slower = change > limit
            val verdict = when {
                slower && grewBytes -> "slower, allocates more"
                slower -> "slower"
                grewBytes -> "allocates more"
                else -> "ok"
            }
            if (verdict != "ok") failures += "${run.name}: $verdict"
            lines += "| ${run.name} | ${fmt(base.time)} | ${fmt(run.time)} ${run.unit} | ${"%+.1f%%".format(Locale.ROOT, change * 100)} | " +
                "${base.bytes?.let(::fmt) ?: "—"} | ${run.bytes?.let(::fmt) ?: "—"} | $verdict |"
        }
        val compared = now.size - unmatched - changedUnits
        lines += ""
        lines += "Compared $compared, unmatched $unmatched, changed units $changedUnits."
        val text = lines.joinToString("\n", postfix = "\n")
        report.get().asFile.apply { parentFile.mkdirs() }.writeText(text)
        logger.lifecycle(text)
        if (compared == 0) {
            throw GradleException("No comparable benchmark scores. Select a matching baseline or use -Pbenchmarks.recordOnly.")
        }
        if (failures.isNotEmpty()) {
            throw GradleException("${failures.size} benchmark(s) regressed by more than ${(limit * 100).toInt()}%:\n" + failures.joinToString("\n"))
        }
    }

    private fun fmt(value: Double): String = if (value >= 100) "%.0f".format(Locale.ROOT, value) else "%.3g".format(Locale.ROOT, value)

    private companion object {
        const val MIN_BYTES = 32.0
    }
}
