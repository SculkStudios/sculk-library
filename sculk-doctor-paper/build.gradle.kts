plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio Doctor on Paper, Folia and Canvas: reads the live server's facts for the runtime checks."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-doctor"))
    api(project(":sculk-paper"))
    compileOnly(libs.paper.api.floor)
}
