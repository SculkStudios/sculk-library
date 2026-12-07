plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio for MiniPlaceholders: Sculk placeholders as a MiniPlaceholders expansion, and MiniPlaceholders " +
    "placeholders as tag resolvers in Sculk templates, on Paper and Velocity (ADR-0040)."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-placeholders"))
    // The server provides Adventure; placeholders cross as tag resolvers.
    compileOnly(libs.adventure.api)
    compileOnly(libs.adventure.minimessage)
    // Apache-2.0; the MiniPlaceholders plugin provides it at runtime, so a second copy would break type identity.
    compileOnly(libs.miniplaceholders.api) { isTransitive = false }
    // The API is a plain library, so the tests run the real expansion registry rather than a stand-in.
    testImplementation(libs.miniplaceholders.api)
    testImplementation(project(":sculk-testkit"))
}
