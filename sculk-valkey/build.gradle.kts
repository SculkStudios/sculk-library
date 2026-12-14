plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio's one Valkey connection, shared by the Valkey cache and network modules."

dependencies {
    api(project(":sculk-coroutines"))
    // MIT, but it brings Netty 4.2 and Reactor, which a plugin must not shade (LICENSING.md); consumers
    // load it through Paper's library loader or their own runtime classpath.
    compileOnly(libs.lettuce)
    testImplementation(libs.lettuce)
    testImplementation(project(":sculk-testkit"))
    testImplementation(libs.coroutines.test)
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}
