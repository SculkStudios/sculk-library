import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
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

// /sculk doctor on the oldest and newest Paper, a pre-release Paper, Folia and Canvas, each at the build
// gradle/servers.json pins, so the environment checks must pass and only the deliberately missing integration is reported.
registerServerSuite(
    "verifyDoctor",
    "Runs the runtime Doctor and /sculk doctor on Paper 1.21.4, 26.3 and 26.4 (alpha channel), Folia and Canvas " +
        "and checks the report.",
    serverMatrix().all,
    runPrefix = "doctor",
    firstPort = 25931,
    resultsPath = "plugins/SculkDoctor/results.properties",
    required = listOf(
        "startup-run-wrote-the-dump",
        "environment-checks-pass",
        "missing-integration-is-reported",
        "modules-are-found-at-one-version",
        "command-waits-for-its-gate",
        "command-shows-the-report",
        "command-needs-the-permission",
    ),
)
