import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.test-plugin")
}

dependencies {
    compileOnly(libs.paper.api.floor)
    implementation(project(":sculk-doctor-paper"))
    implementation(project(":sculk-commands-paper"))
    // Shaded on purpose with LuckPerms absent: the Doctor must report the missing integration.
    implementation(project(":sculk-luckperms"))
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

// /sculk doctor on the oldest and newest Paper, Folia and Canvas, each at the build gradle/servers.json pins,
// so the environment checks must pass and only the deliberately missing integration is reported.
val runs = serverMatrix().all.mapIndexed { index, server ->
    server.label to registerServerRun("doctor${server.id}", server, tasks.shadowJar.flatMap { it.archiveFile }, port = 25931 + index)
}

registerResultsVerification(
    "verifyDoctor",
    "Runs the runtime Doctor and /sculk doctor on Paper 1.21.4 and 26.3, Folia and Canvas and checks the report.",
    runs,
    resultsPath = "plugins/SculkDoctor/results.properties",
    required = listOf(
        "startup-run-wrote-the-dump",
        "environment-checks-pass",
        "missing-integration-is-reported",
        "modules-are-found-at-one-version",
        "command-shows-the-report",
        "command-needs-the-permission",
    ),
)
