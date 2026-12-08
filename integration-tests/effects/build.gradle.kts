import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.test-plugin")
}

dependencies {
    compileOnly(libs.paper.api.floor)
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-effects"))
    implementation(project(":integration-tests:bot-driver"))
}

// Two real clients receive particles, sounds, post effects and waypoints on every Paper anchor,
// Folia and Canvas: ADR-0035. Post effects exist from 26.3 and waypoints from 1.21.11 here, so the
// older anchors prove the UnsupportedCapability answer instead.
val matrix = serverMatrix()
val runs = (matrix.paper + matrix.folia + matrix.canvas).mapIndexed { index, server ->
    server.label to registerServerRun("effects${server.id}", server, tasks.shadowJar.flatMap { it.archiveFile }, port = 25781 + index, client = true)
}

registerResultsVerification(
    "verifyEffects",
    "Shows particles, sounds, post effects and waypoints to two real clients on every Paper anchor, Folia and Canvas.",
    runs,
    resultsPath = "plugins/SculkEffects/results.properties",
    required = listOf(
        "a-shape-reaches-every-viewer-in-range",
        "chosen-viewers-alone-receive-it",
        "frames-follow-their-tracks",
        "an-emitter-follows-its-entity-across-a-teleport",
        "the-budget-thins-a-frame-without-silencing-it",
        "particle-data-reaches-the-client",
        "typed-sculk-particles-reach-the-client",
        "a-cue-plays-its-sounds-in-order-on-time",
        "a-sound-at-a-place-reaches-its-listeners",
        "a-sound-following-an-entity-is-sent-as-the-entitys",
        "post-effects-or-unsupported-capability",
        "waypoints-or-unsupported-capability",
        "hiding-takes-a-player-off-the-locator-bar",
        "closing-the-scope-stops-everything",
    ),
)
