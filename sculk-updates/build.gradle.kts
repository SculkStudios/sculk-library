plugins {
    id("sculk.library")
    id("sculk.serialization")
    id("sculk.publish")
}

description = "Sculk Studio update checks: opt-in, off-thread checks of Modrinth, Hangar or GitHub releases with timeouts and " +
    "caching, a console line and a join notice for permitted players, switchable off by the server owner (ADR-0060)."

// The whole module is experimental (API_POLICY.md); its own code uses its own API without per-file opt-ins.
kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-platform-api"))
    api(project(":sculk-text"))
    api(project(":sculk-permissions"))
    implementation(libs.serialization.json)
    // The server or proxy provides Adventure.
    compileOnly(libs.adventure.api)
    compileOnly(libs.adventure.minimessage)
    testImplementation(project(":sculk-testkit"))
    testImplementation(libs.coroutines.test)
    testImplementation(libs.adventure.api)
    testImplementation(libs.adventure.minimessage)
    testImplementation(libs.adventure.plain)
}
