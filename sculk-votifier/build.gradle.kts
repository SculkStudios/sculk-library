plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio votes from server lists: the typed vote and its handlers owned by a scope, shared by the Paper and Velocity " +
    "Votifier bridges, with a fake that fires votes in tests (ADR-0040)."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-coroutines"))
    // Reads the format of an installed NuVotifier's config.yml; NuVotifier itself is never a dependency.
    implementation(libs.snakeyaml.engine)
    testImplementation(project(":sculk-testkit"))
}
