plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio effects over packets: locator-bar waypoints at a place rather than an entity, through whichever packet " +
    "backend the server runs (ADR-0035, ADR-0039)."

// The whole module is experimental (API_POLICY.md); its own code uses its own API without per-file opt-ins.
kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-effects"))
    api(project(":sculk-packets-api"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
