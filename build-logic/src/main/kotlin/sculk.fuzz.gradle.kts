import studio.sculk.gradle.verificationSourceSet
import studio.sculk.gradle.verificationTests

// Jazzer fuzz targets for the module's parsers of untrusted input, in src/fuzzTest. `fuzzTest` and `fuzzTestJdk25`
// replay each target's seeds and every input that ever failed (src/fuzzTest/resources/<package>/<Class>Inputs/<method>)
// as ordinary JUnit tests; CI runs them on pull requests and on demand. `fuzz` fuzzes one target for a while:
//   ./gradlew :sculk-text:fuzz -Psculk.fuzz.target=studio.sculk.text.AmountsFuzzTest -Psculk.fuzz.duration=60s
// It writes its corpus and any failing input under build/fuzz; copy a failing input into the inputs directory
// with the fix, so the regression stays.

plugins {
    id("sculk.jvm")
}

val fuzzTest = verificationSourceSet("fuzzTest", "jazzer-junit")

dependencies {
    fuzzTest.implementationConfigurationName(project(":tooling:fuzz-support"))
}

verificationTests(fuzzTest, "fuzzTest", "Replays the fuzz targets' seeds and past failures") {
    maxHeapSize = "1g"
}

val fuzzTarget = providers.gradleProperty("sculk.fuzz.target")
val fuzzDuration = providers.gradleProperty("sculk.fuzz.duration").orElse("60s")
val fuzzDirectory = layout.buildDirectory.dir("fuzz")

tasks.register<Test>("fuzz") {
    description = "Fuzzes one target, -Psculk.fuzz.target=<class>, for -Psculk.fuzz.duration (60s by default)."
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    testClassesDirs = fuzzTest.output.classesDirs
    classpath = fuzzTest.runtimeClasspath
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    maxHeapSize = "1g"
    // Jazzer fuzzes one @FuzzTest per JVM and skips the rest, so a run names a class with one, or `<class>.<method>`.
    if (fuzzTarget.isPresent) filter.includeTestsMatching(fuzzTarget.get())
    environment("JAZZER_FUZZ", "1")
    systemProperty("jazzer.max_duration", fuzzDuration.get())
    // By default Jazzer guides only by classes in directories, so Sculk modules on the classpath as jars and the parsers
    // they delegate to would be fuzzed blind.
    systemProperty("jazzer.instrument", "studio.sculk.**,kotlinx.serialization.**,net.kyori.**,org.snakeyaml.**")
    workingDir = fuzzDirectory.get().asFile
    outputs.upToDateWhen { false }
    // A local, so the action captures the provider and not the script (configuration cache).
    val target = fuzzTarget
    doFirst {
        check(target.isPresent) { "Name the fuzz target: -Psculk.fuzz.target=<fully qualified class>[.<method>]." }
        workingDir.mkdirs()
    }
}
