import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-commands-paper"))
}

registerServerSuite(
    "verifyCommands",
    "Runs the command conformance suite on Paper and Folia and checks every result.",
    serverMatrix().paperAndFolia,
    runPrefix = "commands",
    firstPort = 25621,
    resultsPath = "plugins/SculkCommands/results.properties",
    required = listOf("paper-and-interpreter-agree", "written-profile-names-resolve-off-thread-and-run-on-the-senders-thread"),
)
