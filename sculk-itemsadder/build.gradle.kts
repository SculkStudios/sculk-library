plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio for ItemsAdder: ItemsAdder's items, blocks and furniture as a custom-item source, ready once ItemsAdder " +
    "has loaded its data (ADR-0040)."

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
    // An MIT-declared stub of the API of a proprietary plugin; the ItemsAdder plugin provides the real
    // classes at runtime, so the stub is never shaded (LICENSING.md).
    compileOnly(libs.itemsadder.api) { isTransitive = false }
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
