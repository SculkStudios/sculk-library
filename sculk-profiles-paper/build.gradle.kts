plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio profiles on Paper and Folia: lookups answered from the server's online players and user cache " +
    "before Mojang is asked."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-profiles"))
    api(project(":sculk-paper"))
    compileOnly(libs.paper.api.floor)
}
