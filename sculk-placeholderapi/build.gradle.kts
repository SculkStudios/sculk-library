plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio for PlaceholderAPI: Sculk placeholders as a PlaceholderAPI expansion, and PlaceholderAPI placeholders " +
    "in Sculk templates as inserted components, never parsed (ADR-0040)."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-paper"))
    api(project(":sculk-placeholders"))
    compileOnly(libs.paper.api.floor)
    // GPL-3.0; the PlaceholderAPI plugin provides it at runtime. Never shaded (LICENSING.md).
    compileOnly(libs.placeholderapi) { isTransitive = false }
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
