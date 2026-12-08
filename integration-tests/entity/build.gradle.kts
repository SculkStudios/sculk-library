import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-entity"))
    implementation(project(":integration-tests:bot-driver"))
}

// Spawning, chunk unloads, teleports across regions and worlds, pathfinding and goals behave per
// platform, so every Paper anchor runs, with Folia and Canvas. A real client sits on seats, rides
// across regions and worlds, dies with a death message and watches variants, poses and leashes.
// Not peaceful: the zombies it spawns would be removed.
val matrix = serverMatrix()
registerServerSuite(
    "verifyEntity",
    "Spawns, tracks, teleports and walks entities on every Paper anchor, Folia and Canvas.",
    matrix.paper + matrix.folia + matrix.canvas,
    runPrefix = "entity",
    firstPort = 25821,
    resultsPath = "plugins/SculkEntity/results.properties",
    client = true,
    peaceful = false,
    required = listOf(
        "the-spec-is-applied-before-the-entity-enters-the-world",
        "attribute-keys-resolve-on-this-version",
        "an-unusable-spec-spawns-nothing",
        "a-cancelled-spawn-is-refused",
        "removal-is-reported-with-its-reason",
        "closing-the-scope-removes-temporary-and-releases-persistent",
        "a-persistent-entity-is-followed-across-a-chunk-reload",
        "a-temporary-entity-ends-when-its-chunk-unloads",
        "teleport-continues-on-the-destination-thread",
        "teleport-to-another-world-keeps-the-handle",
        "passengers-ride-along-or-stay-behind",
        "a-removed-entity-teleports-nowhere",
        "walk-arrives",
        "walk-gives-up-times-out-or-reports-gone",
        "goals-run-on-the-mobs-thread",
        "a-scoped-goal-leaves-the-mob-with-its-scope",
        "helpers-refuse-the-wrong-thread",
        "a-seat-sits-stands-up-and-leaves-no-entity",
        "a-teleport-carries-a-riding-player-across-regions-and-worlds",
        "a-seated-player-steers-with-their-keys",
        "damage-sources-credit-the-killer-and-word-the-death-message",
        "variants-poses-and-leashes-reach-the-client",
        "a-scoped-modifier-ends-with-its-scope-and-is-gone-after-rejoin",
    ),
)
