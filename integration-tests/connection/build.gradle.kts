import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.test-plugin")
}

dependencies {
    compileOnly(libs.paper.api.floor)
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-connection-paper"))
    implementation(project(":integration-tests:bot-driver"))
}

// Real clients go through gates, steps, cookies, links, transfers and a status ping (ADR-0055): on the
// newest anchor with cookies at login and configuration-phase steps, on the oldest with neither.
val matrix = serverMatrix()
val runs = listOf(matrix.paperFloor, matrix.paperCurrent).mapIndexed { index, server ->
    server.label to registerServerRun(
        "connection${server.id}",
        server,
        tasks.shadowJar.flatMap { it.archiveFile },
        port = 25891 + index,
        client = true,
    )
}

registerResultsVerification(
    "verifyConnection",
    "Drives real clients through login gates, steps, cookies, links, transfers and a status ping on the oldest and newest Paper anchors.",
    runs,
    resultsPath = "plugins/SculkConnection/results.properties",
    required = listOf(
        "a-raw-status-ping-gets-the-rendered-motd",
        "a-denied-login-gets-the-gate-message",
        "an-allowed-login-joins-with-its-preloaded-data",
        "client-information-is-reported",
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
    ),
)
