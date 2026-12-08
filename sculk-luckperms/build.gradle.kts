plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio for LuckPerms: contexts, query options, meta and offline users loaded without blocking a tick, " +
    "as sculk-permissions subjects (ADR-0040)."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-permissions"))
    api(project(":sculk-coroutines"))
    // MIT; the LuckPerms plugin provides these classes at runtime, so a second copy would break type identity.
    compileOnly(libs.luckperms.api)
    testImplementation(project(":sculk-testkit"))
}
