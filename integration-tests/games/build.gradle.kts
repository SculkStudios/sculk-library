import studio.sculk.gradle.registerServerSuite
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-games-paper"))
    implementation(project(":sculk-world"))
    implementation(project(":integration-tests:bot-driver"))
}

// Arenas copied from a template need worlds loaded and deleted at run time, which Folia cannot do: it runs the
// scenarios that fit a fixed arena and skips the others, with the reason (ADR-0034). Real clients are the players.
val matrix = serverMatrix()
registerServerSuite(
    "verifyGames",
    "Copied and fixed arenas, saved and restored players, kits, rejoining, queues, the sweep and closing scopes on every Paper anchor, Folia and Canvas.",
    matrix.paper + matrix.folia + matrix.canvas,
    runPrefix = "games",
    firstPort = 26121,
    resultsPath = "plugins/SculkGames/results.properties",
    client = true,
    required = listOf(
        "a-copied-arena-loads-seats-teams-at-their-spawns-and-vanishes-when-the-game-ends",
        "joining-saves-and-clears-a-player-and-leaving-or-the-end-gives-everything-back",
        "a-kit-reaches-only-the-players-still-in-the-game",
        "a-player-back-within-the-rejoin-time-is-in-the-game-again",
        "a-player-back-after-the-game-ended-is-where-they-were-with-their-own-items",
        "a-second-game-queues-until-the-first-gave-its-arena-back",
        "a-leftover-copy-is-swept-while-the-template-and-a-loaded-world-survive",
        "games-asking-each-other-from-two-threads-both-go-on-and-the-server-ticks",
        "what-a-game-asks-of-another-reaches-it-in-the-order-it-was-asked",
        "nothing-is-left-after-the-scope-closes",
    ),
)
