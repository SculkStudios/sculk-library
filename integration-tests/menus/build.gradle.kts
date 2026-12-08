import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.test-plugin")
}

dependencies {
    compileOnly(libs.paper.api.floor)
    implementation(project(":sculk-inventory"))
    implementation(project(":integration-tests:bot-driver"))
}

// A real client clicks menus on every Paper anchor, Folia and Canvas: the M4 gate's inventory
// ownership tests (ADR-0029).
val matrix = serverMatrix()
val runs = (matrix.paper + matrix.folia + matrix.canvas).mapIndexed { index, server ->
    server.label to registerServerRun("menus${server.id}", server, tasks.shadowJar.flatMap { it.archiveFile }, port = 25701 + index, client = true)
}

registerResultsVerification(
    "verifyMenus",
    "Opens menus for a real client on every Paper anchor, Folia and Canvas and checks clicks, the lock, redraws and ownership.",
    runs,
    resultsPath = "plugins/SculkMenus/results.properties",
    required = listOf(
        "menu-shows",
        "button-runs-on-the-players-thread",
        "player-items-never-enter",
        "title-change-reopens",
        "closing-runs-on-close",
        "exploit-clicks-never-take-a-menu-item",
        "burst-clicks-run-a-button-once-per-click",
        "a-purchase-is-checked-as-the-offer-actually-bought",
        "anvil-prompt-answers-checked-text",
        "trade-menu-trades-and-refuses",
        "tab-switch-shows-the-tabs-items",
        "burst-tab-switches-and-clicks-never-take-an-item",
        "scroll-shows-the-right-rows",
        "a-click-after-the-list-changed-never-gives-a-stale-entry",
        "burst-claims-from-a-live-list-give-each-entry-once",
        "sign-prompt-answers-plain-bounded-lines",
        "sign-prompt-cancels-when-the-player-leaves",
    ),
)
