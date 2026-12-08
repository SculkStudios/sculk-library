import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.test-plugin")
}

dependencies {
    compileOnly(libs.paper.api.floor)
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-chat"))
    implementation(project(":integration-tests:bot-driver"))
}

// Two real clients chat on the oldest and newest Paper anchors and Folia: 1.21.4 routes callback
// clicks through Adventure's callback command, 26.3 through keyed custom clicks (ADR-0054).
val runs = serverMatrix().paperAndFolia.mapIndexed { index, server ->
    server.label to registerServerRun("chat${server.id}", server, tasks.shadowJar.flatMap { it.archiveFile }, port = 25971 + index, client = true)
}

registerResultsVerification(
    "verifyChat",
    "Has two real clients chat through sculk-chat on Paper 1.21.4, 26.3 and Folia, and press callback clicks.",
    runs,
    resultsPath = "plugins/SculkChat/results.properties",
    required = listOf(
        "each-viewer-sees-their-own-format-in-player-chat",
        "a-channel-reaches-only-its-readers",
        "a-mention-is-highlighted-and-heard-by-the-mentioned-player-alone",
        "a-blocking-filter-stops-the-message-and-tells-the-sender",
        "an-injection-attempt-renders-as-literal-text",
        "a-callback-click-runs-once-for-its-player",
        "a-forged-press-for-another-player-runs-nothing",
        "an-unsigned-message-refuses-deletion",
    ),
)
