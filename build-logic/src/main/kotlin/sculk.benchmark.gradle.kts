// JMH benchmarks through kotlinx-benchmark. Never published; run with ./gradlew :benchmarks:benchmarks.

import studio.sculk.gradle.CompareBenchmarks

plugins {
    id("sculk.jvm")
    kotlin("plugin.allopen")
    id("org.jetbrains.kotlinx.benchmark")
}

val libs = versionCatalogs.named("libs")

// JMH subclasses @State classes to generate its harness, and Kotlin classes are final by default.
allOpen {
    annotation("org.openjdk.jmh.annotations.State")
}

dependencies {
    "implementation"(libs.findLibrary("benchmark-runtime").get())
}

benchmark {
    targets {
        register("main")
    }
    configurations {
        named("main") {
            warmups = 3
            iterations = 5
            iterationTime = 1
            iterationTimeUnit = "s"
            outputTimeUnit = "us"
            mode = "avgt"
        }
    }
}

// kotlinx-benchmark adds the compiled benchmarks to its jar by asking, at configuration time, which classpath entries are
// directories. With the configuration cache a fresh checkout has none yet, and the jar would ship without the benchmarks.
tasks.withType<Jar>().configureEach {
    if (name == "mainBenchmarkJar") from(extensions.getByType<SourceSetContainer>().named("main").map { it.output })
}

// Compiling the JMH harness on every build keeps the suite from rotting between runs.
tasks.named("check") {
    dependsOn("assembleBenchmarks")
}

// The settings every recorded number uses: one fork with a 1 GiB heap, average time in nanoseconds and
// the GC profiler's bytes per operation. -Pbenchmarks.quick shortens the iterations for a local look;
// -Pbenchmarks.include=<regex> runs only the matching benchmarks; -Pbenchmarks.profiler=<name> adds a JMH profiler, such as
// stack or jfr, to look at one.
val quick = providers.gradleProperty("benchmarks.quick").isPresent
val include = providers.gradleProperty("benchmarks.include").orElse(".*")
val profiler = providers.gradleProperty("benchmarks.profiler")
val resultsFile = layout.buildDirectory.file("reports/benchmarks/results.json")

val runBenchmarks = tasks.register<JavaExec>("benchmarks") {
    group = "benchmark"
    description = "Runs the JMH suite with fixed settings and the GC profiler, writing build/reports/benchmarks/results.json."
    // kotlinx-benchmark registers its jar task once the project is evaluated.
    dependsOn("mainBenchmarkJar")
    classpath(provider { tasks.named<AbstractArchiveTask>("mainBenchmarkJar").get().archiveFile }, configurations.named("runtimeClasspath"))
    mainClass = "org.openjdk.jmh.Main"
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(25) }
    maxHeapSize = "256m"
    val warmups = if (quick) "1" else "3"
    val iterations = if (quick) "2" else "5"
    // Locals, so the actions capture providers and not the script (configuration cache).
    val filter = include
    val extra = profiler
    val output = resultsFile
    argumentProviders.add {
        listOf(
            filter.get(),
            "-f", "1", "-wi", warmups, "-w", "1s", "-i", iterations, "-r", "1s",
            "-bm", "avgt", "-tu", "ns", "-prof", "gc",
            "-jvmArgs", "-Xms1g -Xmx1g",
            "-rf", "json", "-rff", output.get().asFile.absolutePath,
        ) + extra.map { listOf("-prof", it) }.getOrElse(emptyList())
    }
    outputs.file(output)
    outputs.upToDateWhen { false }
    doFirst { output.get().asFile.parentFile.mkdirs() }
}

tasks.register<CompareBenchmarks>("compareBenchmarks") {
    group = "benchmark"
    description = "Fails when a benchmark in -Pbenchmarks.baseline=<file, from the repository root> got more than 20% slower or allocates more than 20% more."
    val recordOnly = providers.gradleProperty("benchmarks.recordOnly").isPresent
    onlyIf("Comparison was requested without -Pbenchmarks.recordOnly") { !recordOnly }
    mustRunAfter(runBenchmarks)
    results = resultsFile
    baseline = providers.gradleProperty("benchmarks.baseline").map { layout.settingsDirectory.file(it) }
    threshold = providers.gradleProperty("benchmarks.threshold").map(String::toDouble).orElse(0.2)
    report = layout.buildDirectory.file("reports/benchmarks/comparison.md")
}
