plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio connections on Velocity: initial and kick routing with fallback chains, login gates, configuration steps, cookies, " +
    "transfers, server links, client facts and ping rendering (ADR-0055)."

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-connection"))
    api(project(":sculk-velocity"))
    // Velocity brings Adventure; Sculk never declares it.
    compileOnly(libs.velocity.api)
    testImplementation(project(":sculk-testkit"))
}

// Velocity 4 publishes its API as a Java 25 library and runs only on Java 25, so compiling against
// it is safe; this module's own bytecode stays at 21 like every other.
configurations.compileClasspath {
    attributes { attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25) }
}
