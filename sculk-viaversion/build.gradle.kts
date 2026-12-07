plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio for ViaVersion: the protocol each player's client speaks, through viaversion-api only (ADR-0040)."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-core"))
    // MIT, unlike the GPL-3.0 plugin; never against ViaVersion's implementation (LICENSING.md). The
    // ViaVersion plugin provides these classes at runtime.
    compileOnly(libs.viaversion.api) { isTransitive = false }
    testImplementation(project(":sculk-testkit"))
}
