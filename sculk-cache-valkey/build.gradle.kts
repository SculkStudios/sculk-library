plugins {
    id("sculk.library")
    id("sculk.publish")
    id("sculk.fuzz")
}

description =
    "Sculk Studio caching shared through Valkey: the sculk-cache contract, with values and invalidations published to every server."

dependencies {
    api(project(":sculk-cache"))
    api(project(":sculk-valkey"))
    api(libs.serialization.cbor)
    // MIT, but it brings Netty 4.2 and Reactor, which a plugin must not shade (LICENSING.md); consumers
    // load it through Paper's library loader or their own runtime classpath.
    compileOnly(libs.lettuce)
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
        optIn.add("kotlinx.serialization.ExperimentalSerializationApi")
    }
}
