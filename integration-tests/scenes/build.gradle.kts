import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-scenes"))
    implementation(project(":integration-tests:bot-driver"))
}

// Two real clients watch display entities on every Paper anchor, Folia and Canvas: ADR-0032.
val matrix = serverMatrix()
registerServerSuite(
    "verifyScenes",
    "Shows scenes to two real clients on every Paper anchor, Folia and Canvas and checks the display entities they see.",
    matrix.paper + matrix.folia + matrix.canvas,
    runPrefix = "scenes",
    firstPort = 25741,
    resultsPath = "plugins/SculkScenes/results.properties",
    client = true,
    required = listOf(
        "a-scene-spawns-every-kind-of-display",
        "an-update-sends-only-what-changed",
        "stacked-lines-shrink-and-send-only-the-lines-that-changed",
        "shadow-and-glow-reach-the-client",
        "only-chosen-players-see-it",
        "per-viewer-text-reaches-each-viewer-alone",
        "a-texts-own-values-are-text-and-a-changed-one-rewrites-that-text-alone",
        "an-animation-hands-each-linear-segment-to-the-client",
        "clicks-on-an-interaction-run-on-the-players-thread-once-each",
        "a-click-flood-from-both-hands-runs-a-handler-once-per-cooldown",
        "a-player-the-scene-is-hidden-from-cannot-click-it",
        "it-waits-for-its-chunk-to-load",
        "it-comes-back-after-its-chunk-unloads",
        "it-follows-across-a-far-teleport",
        "placed-scenes-follow-a-world-that-loads-late-unloads-and-loads-again",
        "closing-the-scope-removes-everything",
    ),
)
