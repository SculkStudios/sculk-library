plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio votes on Paper and Folia: NuVotifier, or a fork keeping its API, as typed votes with the voter's UUID " +
    "when the server knows them, handlers owned by a scope (ADR-0040)."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-votifier"))
    api(project(":sculk-paper"))
    compileOnly(libs.paper.api.floor)
    // GPL-3.0; the NuVotifier plugin provides these classes at runtime. Never shaded (LICENSING.md).
    compileOnly(libs.nuvotifier.api) { isTransitive = false }
    compileOnly(libs.nuvotifier.bukkit) { isTransitive = false }
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
