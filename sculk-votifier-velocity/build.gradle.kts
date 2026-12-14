plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio votes on Velocity: NuVotifier running on the proxy as typed votes with the voter's UUID when they are " +
    "connected, handlers owned by a scope (ADR-0040)."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-votifier"))
    api(project(":sculk-velocity"))
    compileOnly(libs.velocity.api)
    // GPL-3.0; the NuVotifier plugin provides these classes at runtime. Never shaded (LICENSING.md).
    compileOnly(libs.nuvotifier.api) { isTransitive = false }
    compileOnly(libs.nuvotifier.velocity) { isTransitive = false }
    testImplementation(project(":sculk-testkit"))
}

// Velocity 4 publishes its API as a Java 25 library and runs only on Java 25, so compiling against
// it is safe; this module's own bytecode stays at 21 like every other.
configurations.compileClasspath {
    attributes { attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25) }
}
