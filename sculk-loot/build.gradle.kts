plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio loot: typed rules that add to or replace the loot a table generates, with luck and the looter respected."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-items"))
    api(project(":sculk-paper"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
}
