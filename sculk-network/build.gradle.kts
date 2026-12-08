plugins {
    id("sculk.library")
    id("sculk.publish")
    id("sculk.serialization")
    id("sculk.lincheck")
    id("sculk.fuzz")
}

description =
    "Sculk Studio networking: typed messages and requests in authenticated frames, a transport SPI and the plugin-messaging transport."

dependencies {
    api(project(":sculk-platform-api"))
    api(libs.serialization.cbor)
    testImplementation(project(":sculk-testkit"))
}

// The whole module is experimental (API_POLICY.md); its own code uses its own API without per-file opt-ins.
kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
        optIn.add("kotlinx.serialization.ExperimentalSerializationApi")
    }
}
