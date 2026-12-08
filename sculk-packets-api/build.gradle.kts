plugins {
    id("sculk.library")
    id("sculk.publish")
    id("sculk.lincheck")
}

description =
    "Sculk Studio packets: typed send, observe and guard, client blocks and virtual entities over whichever packet backend " +
    "the server runs, PacketEvents or ProtocolLib (ADR-0039)."

// The whole module is experimental (API_POLICY.md); its own code uses its own API without per-file opt-ins.
kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-platform-api"))
    // The server provides Adventure; custom names and display text are components.
    compileOnly(libs.adventure.api)
    testImplementation(libs.adventure.api)
    testImplementation(project(":sculk-testkit"))
}
