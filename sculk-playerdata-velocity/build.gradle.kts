plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio player data on Velocity: profiles loaded in LoginEvent through the login preloads and held from " +
    "PostLoginEvent to DisconnectEvent."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-playerdata"))
    api(project(":sculk-connection-velocity"))
    compileOnly(libs.velocity.api)
}

// Velocity 4 publishes its API as a Java 25 library and runs only on Java 25, so compiling against
// it is safe; this module's own bytecode stays at 21 like every other.
configurations.compileClasspath {
    attributes { attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25) }
}
