plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio resource packs on Velocity: proxy-level packs with their own ids, followed through the same states as on Paper."

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-resourcepack"))
    api(project(":sculk-velocity"))
    // Velocity brings Adventure; Sculk never declares it.
    compileOnly(libs.velocity.api)
}

// Velocity 4 publishes its API as a Java 25 library and runs only on Java 25, so compiling against
// it is safe; this module's own bytecode stays at 21 like every other.
configurations.compileClasspath {
    attributes { attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25) }
}
