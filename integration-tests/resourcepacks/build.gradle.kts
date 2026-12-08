import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-resourcepack"))
    implementation(project(":sculk-resourcepack-ktor"))
    // A plugin loads Ktor through Paper's libraries (ADR-0042); this test plugin, never published, shades it.
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
    implementation(project(":integration-tests:bot-driver"))
}

// Real clients answer a required join pack served by the embedded host (ADR-0043): through the
// configuration phase on the newest stable anchor and a pre-release one, on join with a hold on the oldest,
// which has no configuration hook.
val matrix = serverMatrix()
val runs = listOfNotNull(matrix.paperFloor, matrix.paperCurrent, matrix.paperPreview).mapIndexed { index, server ->
    server.label to registerServerRun(
        "resourcepacks${server.id}",
        server,
        tasks.shadowJar.flatMap { it.archiveFile },
        port = 25871 + index,
        systemProperties = mapOf("sculk.itest.packHostPort" to (25971 + index).toString()),
        client = true,
    )
}

registerResultsVerification(
    "verifyResourcePacks",
    "Sends a required pack from the embedded host to real clients on the oldest and newest Paper anchors and a pre-release one.",
    runs,
    resultsPath = "plugins/SculkResourcePacks/results.properties",
    required = listOf(
        "pack-format-comes-from-the-server-jar",
        "the-delivery-path-follows-the-api",
        "the-host-serves-the-pack-with-its-sha1-and-304",
        "glyph-widths-come-from-the-served-pack",
        "a-loaded-join-pack-walks-every-state",
        "the-player-enters-after-the-pack-on-the-configuration-path",
        "status-events-during-configuration",
        "an-in-game-offer-is-awaited-and-removed",
        "a-pack-built-from-the-model-loads",
        "a-declined-required-pack-kicks-with-the-message",
        "a-silent-client-is-kicked-when-the-hold-times-out",
        "a-held-player-cannot-act-on-the-join-path",
    ),
)
