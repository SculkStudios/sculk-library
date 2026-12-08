import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-presentation"))
    implementation(project(":integration-tests:bot-driver"))
}

// A real client watches every surface on every Paper anchor, Folia (no sidebar) and Canvas
// (scoreboard writes on the global tick): ADR-0030.
val matrix = serverMatrix()
registerServerSuite(
    "verifyHud",
    "Shows a HUD to a real client on every Paper anchor, Folia and Canvas and checks what it sees as values change.",
    matrix.paper + matrix.folia + matrix.canvas,
    runPrefix = "hud",
    firstPort = 25721,
    resultsPath = "plugins/SculkHud/results.properties",
    client = true,
    required = listOf(
        "surfaces-show",
        "a-change-redraws-what-used-it",
        "sidebar-sections-stack-by-priority-around-the-layouts-lines",
        "sidebar-numbers-show-fixed-text-and-styled-scores",
        "sidebar-yields-to-another-board",
        "nametag-yields-to-another-team",
        "titles-render-placeholders",
        "tab-list-names-and-order-reach-the-client",
        "a-player-unlisted-for-one-viewer-leaves-only-that-tab-list",
        "a-book-opens-without-being-given",
        "closing-removes-everything",
        "a-default-hud-shows-to-everyone-and-each-joining-player",
        "hud-rules-follow-permissions-and-a-hidden-hud-stays-hidden",
        "a-new-huds-sweeps-stale-name-teams",
        "shutdown-removes-the-hud",
        "shutdown-leaves-no-name-teams-on-the-main-board",
    ),
)
