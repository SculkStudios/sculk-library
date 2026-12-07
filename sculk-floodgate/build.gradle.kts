plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio for Floodgate: which players joined from Bedrock, with their device, input and UI mode, " +
    "for adapting menus and messages (ADR-0040)."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-core"))
    // MIT. Published only as snapshots, pinned by timestamp (ADR-0040); the Floodgate plugin provides
    // these classes at runtime. Geyser common holds the device, input and UI enums FloodgatePlayer returns.
    compileOnly(libs.floodgate.api) { isTransitive = false }
    compileOnly(libs.geyser.common) { isTransitive = false }
    testImplementation(project(":sculk-testkit"))
}
