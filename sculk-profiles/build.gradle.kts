plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio profiles: Mojang names, UUIDs and signed skins looked up without blocking a thread, cached, " +
    "rate-limit aware, and answered from the server's own players first where a platform index is installed."

// The whole module is experimental (API_POLICY.md); its own code uses its own API without per-file opt-ins.
kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-cache"))
    implementation(libs.serialization.json)
    testImplementation(project(":sculk-testkit"))
    testImplementation(libs.coroutines.test)
}
