import studio.sculk.gradle.PublishedModules
import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun
import studio.sculk.gradle.serverMatrix
import studio.sculk.gradle.whenAllProjectsEvaluated

plugins {
    id("sculk.test-plugin")
}

dependencies {
    compileOnly(libs.paper.api.floor)
}

// sculk-paper-all's members, shaded as a plugin built on it would: every module that runs on Paper.
whenAllProjectsEvaluated {
    dependencies {
        PublishedModules.paperSide(rootProject).forEach { implementation(project(it.path)) }
    }
}

// What a plugin on every Paper module of Sculk pays at enable, cold (PERFORMANCE.md). Timed numbers only
// compare within one machine, so it runs on demand, never in CI; run it a few times and read the spread.
val run = registerServerRun("startupPaper263", serverMatrix().paperCurrent, tasks.shadowJar.flatMap { it.archiveFile }, port = 26021)

registerResultsVerification(
    "runStartup",
    "Enables a plugin on every Paper module of Sculk on Paper 26.3 and reports the time and classes each module's first use costs.",
    listOf("Paper 26.3" to run),
    resultsPath = "plugins/SculkStartup/results.properties",
    required = listOf("attach", "total"),
)
