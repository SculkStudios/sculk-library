plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio packets over ProtocolLib, a best-effort packet backend (ADR-0039). ProtocolLib is never bundled."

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
    // GPL-2.0-or-later (LICENSING.md): compiled against 5.4.0, provided by the operator's ProtocolLib plugin, never shaded.
    compileOnly(libs.protocollib) { isTransitive = false }
}
