plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio NPCs over packets: player NPCs drawn per viewer where Paper has no mannequins (1.21.4), and per-viewer " +
    "names everywhere, through whichever packet backend the server runs (ADR-0033, ADR-0047)."

// The whole module is experimental (API_POLICY.md); its own code uses its own API without per-file opt-ins.
kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-npcs"))
    api(project(":sculk-packets-api"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
