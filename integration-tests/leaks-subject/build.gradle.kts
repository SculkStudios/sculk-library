// The plugin the leak suite disables and expects to be collected: it uses as much of Sculk at once
// as a real plugin would. Built only to run beside the watcher in :integration-tests:leaks.

plugins {
    id("sculk.test-plugin")
    kotlin("plugin.serialization")
}

dependencies {
    compileOnly(libs.paper.api.floor)
    implementation(libs.serialization.core)
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-commands-paper"))
    implementation(project(":sculk-config"))
    implementation(project(":sculk-text"))
    implementation(project(":sculk-placeholders"))
    implementation(project(":sculk-items"))
    implementation(project(":sculk-inventory"))
    implementation(project(":sculk-dialogs"))
    implementation(project(":sculk-presentation"))
    implementation(project(":sculk-scenes"))
    implementation(project(":sculk-npcs"))
    implementation(project(":sculk-npcs-packets"))
    implementation(project(":sculk-effects"))
    implementation(project(":sculk-world"))
    implementation(project(":sculk-data"))
    implementation(project(":sculk-data-sqlite"))
    implementation(project(":sculk-cache"))
    implementation(project(":sculk-cache-caffeine"))
    implementation(project(":sculk-web"))
    implementation(project(":sculk-web-ktor"))
    implementation(project(":sculk-resourcepack-ktor"))
    implementation(project(":sculk-network"))
    implementation(project(":sculk-packets-api"))
    implementation(project(":sculk-packets-packetevents"))
    // A plugin loads Ktor through Paper's libraries (ADR-0042); this test plugin, never published, shades it,
    // so every class it uses is in the one loader the suite expects to be collected.
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.cio)
}
