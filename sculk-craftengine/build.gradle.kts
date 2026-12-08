plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio for CraftEngine: CraftEngine's items, blocks and furniture as a custom-item source, ready once CraftEngine " +
    "has loaded them (ADR-0040)."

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
    // GPL-3.0, as both API artifacts' POMs declare; the CraftEngine plugin provides these classes at
    // runtime. Never shaded (LICENSING.md).
    compileOnly(libs.craftengine.core) { isTransitive = false }
    compileOnly(libs.craftengine.bukkit) { isTransitive = false }
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
