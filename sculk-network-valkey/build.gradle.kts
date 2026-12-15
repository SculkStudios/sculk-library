plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio networking over Valkey pub/sub, which reaches servers with no players online."

dependencies {
    api(project(":sculk-network"))
    api(project(":sculk-valkey"))
    // MIT, but it brings Netty 4.2 and Reactor, which a plugin must not shade (LICENSING.md); consumers
    // load it through Paper's library loader or their own runtime classpath.
    compileOnly(libs.lettuce)
    testImplementation(project(":sculk-testkit"))
    testImplementation(libs.coroutines.test)
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}
