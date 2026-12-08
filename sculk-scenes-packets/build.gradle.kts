plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio scenes over packets: per-viewer text for everyone on one shared display entity, through whichever packet " +
    "backend the server runs (ADR-0032, ADR-0039)."

// The whole module is experimental (API_POLICY.md); its own code uses its own API without per-file opt-ins.
kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-scenes"))
    api(project(":sculk-packets-api"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
