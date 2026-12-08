plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio packets over PacketEvents, the primary packet backend (ADR-0039). PacketEvents is never bundled."

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-packets-api"))
    api(project(":sculk-paper"))
    implementation(project(":sculk-packets-paper"))
    compileOnly(libs.paper.api.floor)
    // GPL-3.0 (LICENSING.md): compiled against, provided by the operator's PacketEvents plugin, never shaded.
    // Its own dependencies (Adventure, Netty, gson) are the server's at run time.
    compileOnly(libs.packetevents.api) { isTransitive = false }
    compileOnly(libs.packetevents.spigot) { isTransitive = false }
    testImplementation(libs.paper.api.floor)
}
