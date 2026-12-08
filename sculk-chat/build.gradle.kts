plugins {
    id("sculk.paper-adapters")
    id("sculk.publish")
    id("sculk.fuzz")
}

description =
    "Sculk Studio chat: per-viewer formats over Paper's chat renderer with signatures kept, channels, mentions, filters and " +
    "moderation hooks, and scope-owned click callbacks, on Paper, Folia and Canvas."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-paper"))
    api(project(":sculk-text"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(libs.adventure.plain)
    testImplementation(project(":sculk-testkit"))
}
