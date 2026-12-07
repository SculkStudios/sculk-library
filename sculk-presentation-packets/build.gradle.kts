plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio presentation over packets: sidebars, nametags and below-name lines for Huds without the server's scoreboards, " +
    "so on Folia too, through whichever packet backend the server runs (ADR-0023, ADR-0039)."

// The whole module is experimental (API_POLICY.md); its own code uses its own API without per-file opt-ins.
kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-presentation"))
    api(project(":sculk-packets-api"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
