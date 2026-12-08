plugins {
    id("sculk.paper-adapters")
    id("sculk.publish")
}

description =
    "Sculk Studio effects: keyframe animation, particle shapes and emitters under a per-player budget, sound cues, " +
    "post effects and waypoints on Paper, Folia and Canvas (ADR-0035)."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-paper"))
    // Sound and particle names in configuration resolve through the lenient registry names.
    api(project(":sculk-registry"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
