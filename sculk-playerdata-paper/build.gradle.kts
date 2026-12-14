plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio player data on Paper and Folia: profiles loaded in AsyncPlayerPreLoginEvent through the login preloads, " +
    "held from join to quit, and kept for players already online when the data opens."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-playerdata"))
    api(project(":sculk-connection-paper"))
    compileOnly(libs.paper.api.floor)
}
