import studio.sculk.gradle.serverMatrix
import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun

plugins {
    id("sculk.test-plugin")
}

dependencies {
    compileOnly(libs.paper.api.floor)
    implementation(project(":sculk-commands-paper"))
}

val runs = serverMatrix().paperAndFolia.mapIndexed { index, server ->
    server.label to
        registerServerRun("commands${server.id}", server, tasks.shadowJar.flatMap { it.archiveFile }, port = 25621 + index)
}

registerResultsVerification(
    "verifyCommands",
    "Runs the command conformance suite on Paper and Folia and checks every result.",
    runs,
    resultsPath = "plugins/SculkCommands/results.properties",
    required = listOf("paper-and-interpreter-agree", "written-profile-names-resolve-off-thread-and-run-on-the-senders-thread"),
)
