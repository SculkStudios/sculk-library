import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.test-plugin")
}

dependencies {
    compileOnly(libs.paper.api.floor)
    implementation(project(":sculk-world"))
    implementation(project(":integration-tests:bot-driver"))
}

// Game rules are named by registry key from 1.21.11, world clocks arrive in 26.3 and the level layout
// changes in 26.1, so every Paper anchor runs, with Folia and Canvas for region batches and their
// refusals (ADR-0034, ADR-0045). A real client sees player borders.
val matrix = serverMatrix()
val runs = (matrix.paper + matrix.folia + matrix.canvas).mapIndexed { index, server ->
    server.label to registerServerRun("world${server.id}", server, tasks.shadowJar.flatMap { it.archiveFile }, port = 25771 + index, client = true)
}

registerResultsVerification(
    "verifyWorld",
    "Game rules, clocks, chunk tickets, region batches, world keys and storage, borders, ray tracing and world lifecycle on every Paper anchor, Folia and Canvas.",
    runs,
    resultsPath = "plugins/SculkWorld/results.properties",
    required = listOf(
        "vanilla-rules-read-on-every-version",
        "renamed-rules-reach-papers-own-constants",
        "inverted-rules-keep-their-meaning",
        "fire-radius-on-every-version",
        "defaults-are-vanillas",
        "out-of-range-values-are-refused",
        "set-hops-to-the-global-region",
        "set-now-refuses-other-threads",
        "changes-are-observed",
        "available-lists-the-servers-rules",
        "clocks-or-unsupported-capability",
        "clock-writes-hop-and-read-back",
        "timelines-follow-their-clock",
        "worlds-are-found-by-key-and-by-name",
        "storage-paths-match-the-servers-layout",
        "chunk-tickets-hold-and-release",
        "chunk-tickets-close-with-their-scope",
        "batches-edit-every-block-on-its-own-region",
        "closing-a-batch-stops-it",
        "world-borders-change-on-the-global-region",
        "rays-hit-blocks-and-entities",
        "worlds-are-created-and-unloaded-where-the-server-allows",
        "player-borders-reach-only-their-player",
        "player-files-are-where-the-server-saves-them",
        "block-entities-are-written-with-their-blocks",
        "a-block-entity-that-does-not-fit-is-refused",
        "a-block-entity-batch-reaches-the-client",
        "game-events-are-emitted-heard-and-received-by-sensors",
    ),
)
