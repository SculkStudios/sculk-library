import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-inventory"))
    implementation(project(":integration-tests:bot-driver"))
}

// A real client clicks menus on every Paper anchor, Folia and Canvas to test inventory ownership (ADR-0029).
val matrix = serverMatrix()
registerServerSuite(
    "verifyMenus",
    "Opens menus for a real client on every Paper anchor, Folia and Canvas and checks clicks, the lock, redraws and ownership.",
    matrix.paper + matrix.folia + matrix.canvas,
    runPrefix = "menus",
    firstPort = 25701,
    resultsPath = "plugins/SculkMenus/results.properties",
    client = true,
    required = listOf(
        "menu-shows",
        "button-runs-on-the-players-thread",
        "player-items-never-enter",
        "title-change-reopens",
        "closing-runs-on-close",
        "own-values-win-over-the-menus-placeholders",
        "exploit-clicks-never-take-a-menu-item",
        "burst-clicks-run-a-button-once-per-click",
        "a-purchase-is-checked-as-the-offer-actually-bought",
        "anvil-prompt-answers-checked-text",
        "anvil-ask-returns-the-answer-or-why-not",
        "trade-menu-trades-and-refuses",
        "tab-switch-shows-the-tabs-items",
        "burst-tab-switches-and-clicks-never-take-an-item",
        "scroll-shows-the-right-rows",
        "a-click-after-the-list-changed-never-gives-a-stale-entry",
        "burst-claims-from-a-live-list-give-each-entry-once",
        "sign-prompt-answers-plain-bounded-lines",
        "sign-prompt-cancels-when-the-player-leaves",
        "input-slot-takes-only-what-it-accepts",
        "input-exploit-clicks-conserve-every-item",
        "closing-during-clicks-gives-every-input-item-back",
        "a-bank-button-takes-the-input-items-once",
        "leaving-gives-input-items-back",
        "input-clicks-racing-ticks-redraws-and-reopens-conserve-every-item",
        "disconnecting-mid-clicks-gives-every-input-item-back",
        "back-and-forward-reopen-the-pushed-menus",
        "a-confirm-preset-answers-once",
        "a-pick-amount-preset-answers-the-amount-shown",
        "a-ticking-menu-animates-its-frames",
        "a-workstation-opens-without-its-block-and-hands-back-what-it-held",
        "runtime-close-closes-menus-and-gives-input-items-back",
    ),
)
