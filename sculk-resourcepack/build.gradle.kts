plugins {
    id("sculk.paper-adapters")
    id("sculk.publish")
}

description =
    "Sculk Studio resource packs: pack descriptors and per-player stacks with awaited statuses, required-pack policies, " +
    "configuration-phase sending, a hosting SPI, pack.mcmeta from the server's version and glyph widths from pack fonts (ADR-0043)."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-paper"))
    api(project(":sculk-text"))
    api(project(":sculk-resourcepack-model"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
    testImplementation(project(":sculk-tooling-core"))
}
