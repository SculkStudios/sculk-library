plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio web on Ktor's CIO engine: the sculk-web routes served over a real socket."

dependencies {
    api(project(":sculk-web"))
    // Apache-2.0, but it brings its own coroutines, kotlinx-io and network stack, which a plugin must not
    // shade next to the server's (LICENSING.md); consumers load it through Paper's library loader.
    compileOnly(libs.ktor.server.core)
    compileOnly(libs.ktor.server.cio)
    testImplementation(libs.ktor.server.core)
    testImplementation(libs.ktor.server.cio)
    testImplementation(project(":sculk-testkit"))
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}
