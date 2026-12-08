plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio advancements: custom advancements written as a datapack at bootstrap, granted and revoked by the plugin, " +
    "on Paper, Folia and Canvas."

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
