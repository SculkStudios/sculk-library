plugins {
    id("sculk.paper-adapters")
    id("sculk.publish")
}

description =
    "Sculk Studio worlds: typed game rules, world clocks and timelines, region-partitioned block batches, chunk tickets, world keys, " +
    "borders, ray tracing, and world creation and unloading on Paper, Folia and Canvas."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-paper"))
    // Block names in configuration resolve through the lenient registry names.
    api(project(":sculk-registry"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
