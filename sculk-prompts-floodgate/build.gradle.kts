plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio prompts on Bedrock: questions asked through sculk-prompts reach Bedrock players as native forms " +
    "through Floodgate (ADR-0040)."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-prompts"))
    api(project(":sculk-floodgate"))
    // MIT. The Floodgate plugin carries both at runtime; without it the forms are never loaded.
    compileOnly(libs.floodgate.api) { isTransitive = false }
    compileOnly(libs.cumulus) { isTransitive = false }
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(libs.cumulus) { isTransitive = false }
    testImplementation(libs.coroutines.test)
}
