plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio update checks on Paper and Folia: permitted players hear about an available update as they join, " +
    "once per version."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-updates"))
    api(project(":sculk-paper"))
    compileOnly(libs.paper.api.floor)
}
