plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio web: a small embedded HTTP layer with routes as data, request limits, token and webhook-signature auth, " +
    "safe file serving and a health endpoint, on a pluggable engine (ADR-0042)."

dependencies {
    api(project(":sculk-coroutines"))
    testImplementation(project(":sculk-testkit"))
}

// The whole module is experimental (API_POLICY.md); its own code uses its own API without per-file opt-ins.
kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}
