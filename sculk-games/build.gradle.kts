plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio games: minigame state machines with a scope per state, countdowns with a minimum-player rule, participants, " +
    "teams, rejoins, instance pools with matchmaking, and a server-free tester for game flow."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-coroutines"))
    api(project(":sculk-events"))
    // Team colours are Adventure's; the server or proxy provides it.
    compileOnly(libs.adventure.api)
    // GameTester drives a FakeExecutor; a plugin that tests with it already has the test kit on its test classpath.
    compileOnly(project(":sculk-testkit"))
    testImplementation(project(":sculk-testkit"))
}
