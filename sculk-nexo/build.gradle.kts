plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio for Nexo: Nexo's items, blocks and furniture as a custom-item source, ready once Nexo has loaded them (ADR-0040)."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-paper"))
    api(project(":sculk-items"))
    compileOnly(libs.paper.api.floor)
    // Proprietary, with no published API licence: compiled against, never shaded or redistributed
    // (LICENSING.md). The Nexo plugin provides these classes at runtime.
    compileOnly(libs.nexo) { isTransitive = false }
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
