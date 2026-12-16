import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-connection-paper"))
    implementation(project(":sculk-playerdata-paper"))
    implementation(project(":integration-tests:bot-driver"))
}

// Real clients go through gates, steps, cookies, links, transfers and a status ping (ADR-0055): on the
// newest anchor, a pre-release one, Folia and Canvas with cookies at login and configuration-phase steps, on the oldest
// with neither.
val matrix = serverMatrix()
registerServerSuite(
    "verifyConnection",
    "Drives real clients through login gates, steps, cookies, links, transfers and a status ping on the oldest and newest Paper anchors, " +
        "a pre-release one, Folia and Canvas.",
    listOfNotNull(matrix.paperFloor, matrix.paperCurrent, matrix.paperPreview) + matrix.folia + matrix.canvas,
    runPrefix = "connection",
    firstPort = 25891,
    resultsPath = "plugins/SculkConnection/results.properties",
    client = true,
    required = listOf(
        "a-raw-status-ping-gets-the-rendered-motd",
        "the-ping-contact-is-sent-where-the-server-has-one",
        "a-denied-login-gets-the-gate-message",
        "an-allowed-login-joins-with-its-preloaded-data",
        "client-information-is-reported",
        "of-two-logins-of-one-player-the-one-that-ends-releases-only-its-own-data",
        "a-player-who-leaves-releases-their-data",
        "a-slow-preload-times-out-on-time-and-releases-its-late-value",
        "steps-run-in-order-in-the-phase-the-server-has",
        "a-step-can-turn-a-player-away",
        "a-signed-cookie-round-trips-through-the-client",
        "a-forged-or-tampered-cookie-is-refused",
        "login-cookies-follow-the-api",
        "a-forged-login-cookie-is-refused-at-the-gate",
        "server-links-reach-the-client",
        "a-transfer-sends-the-validated-host-and-port",
        "the-spawn-hook-places-the-player",
        "a-quit-observer-can-change-the-profile-and-it-is-saved",
    ),
)
