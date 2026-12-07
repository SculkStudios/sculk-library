plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio resource packs served by an embedded host on sculk-web-ktor, with SHA-1 entity tags, 304 and rate limits."

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-resourcepack"))
    api(project(":sculk-web-ktor"))
    // As in sculk-web-ktor: Ktor is never shaded, and consumers load it through Paper's library loader.
    compileOnly(libs.ktor.server.core)
    compileOnly(libs.ktor.server.cio)
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.ktor.server.core)
    testImplementation(libs.ktor.server.cio)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
