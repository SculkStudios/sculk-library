plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio games on Paper: player snapshots restored on leave, countdowns as boss bars, titles and sounds, team chat and " +
    "friendly fire, arenas in loaded worlds or copied from template worlds, on Paper, Folia and Canvas."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-games"))
    api(project(":sculk-paper"))
    api(project(":sculk-world"))
    api(project(":sculk-presentation"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
