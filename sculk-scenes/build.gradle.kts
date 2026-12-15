plugins {
    id("sculk.library")
    id("sculk.serialization")
    id("sculk.publish")
}

description =
    "Sculk Studio scenes: holograms, labels and simple models over display entities on Paper, Folia and Canvas (ADR-0032)."

dependencies {
    api(project(":sculk-paper"))
    api(project(":sculk-placeholders"))
    api(project(":sculk-items"))
    // Tracks, easings and interpolators drive Scene.animate (ADR-0035).
    api(project(":sculk-effects"))
    // Placed scenes keep their places in a configuration file.
    api(project(":sculk-config"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}

// The whole module is experimental (API_POLICY.md); its own code uses its own API without per-file opt-ins.
kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}
