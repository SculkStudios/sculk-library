plugins {
    id("sculk.library")
    id("sculk.publish")
    id("sculk.fuzz")
}

description =
    "Sculk Studio connections, platform-neutral: login gates with preloaded data, configuration steps, typed and signed cookies, " +
    "validated transfers, server links, client facts, server-list rendering and proxy routing decisions (ADR-0055)."

// The whole module is experimental (API_POLICY.md); its own code uses its own API without per-file opt-ins.
kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-platform-api"))
    api(project(":sculk-text"))
    // The server or proxy provides Adventure; tests bring their own.
    compileOnly(libs.adventure.api)
    compileOnly(libs.adventure.minimessage)
    testImplementation(libs.adventure.api)
    testImplementation(libs.adventure.minimessage)
    testImplementation(libs.adventure.plain)
    testImplementation(libs.coroutines.test)
}
