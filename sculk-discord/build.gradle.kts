plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio Discord: a backend-neutral Components V2 message tree with validation and markdown escaping, webhooks over " +
    "plain HTTP, slash command specs, typed interactions and collectors, and a backend SPI (ADR-0044)."

dependencies {
    api(project(":sculk-coroutines"))
    api(libs.serialization.json)
    testImplementation(project(":sculk-testkit"))
}

// The whole module is experimental (API_POLICY.md); its own code uses its own API without per-file opt-ins.
kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}
