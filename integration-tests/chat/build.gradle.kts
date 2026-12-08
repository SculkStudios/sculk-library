import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-chat"))
    implementation(project(":integration-tests:bot-driver"))
}

// Two real clients chat on the oldest and newest Paper anchors and Folia: 1.21.4 routes callback
// clicks through Adventure's callback command, 26.3 through keyed custom clicks (ADR-0054).
registerServerSuite(
    "verifyChat",
    "Has two real clients chat through sculk-chat on Paper 1.21.4, 26.3, the 26.4 release candidate and Folia, and press callback clicks.",
    serverMatrix().paperAndFolia,
    runPrefix = "chat",
    firstPort = 25971,
    resultsPath = "plugins/SculkChat/results.properties",
    client = true,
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
