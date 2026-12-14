plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio leaderboards shared through Valkey: every board a sorted set, ranked by Valkey itself."

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-leaderboards"))
    api(project(":sculk-valkey"))
    // MIT, but it brings Netty 4.2 and Reactor, which a plugin must not shade (LICENSING.md); consumers
    // load it through Paper's library loader or their own runtime classpath.
    compileOnly(libs.lettuce)
    testImplementation(libs.lettuce)
    testImplementation(project(":sculk-testkit"))
    testImplementation(libs.coroutines.test)
}
