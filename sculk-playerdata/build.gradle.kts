plugins {
    id("sculk.library")
    id("sculk.serialization")
    id("sculk.publish")
}

description =
    "Sculk Studio player data, platform-neutral: one typed profile per player, loaded before join, live in memory while " +
    "online, saved on quit, on an interval and at shutdown, with serialised writes per player and SQL or file stores."

// The whole module is experimental (API_POLICY.md); its own code uses its own API without per-file opt-ins.
kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-core"))
    api(project(":sculk-coroutines"))
    api(project(":sculk-data"))
    // PlayerHandoff takes a Network, to tell the other servers the moment a profile is let go.
    api(project(":sculk-network"))
    implementation(libs.serialization.json)
    // The server or proxy provides Adventure, for the kick message; tests bring their own.
    compileOnly(libs.adventure.api)
    testImplementation(project(":sculk-data-sqlite"))
    testImplementation(project(":sculk-testkit"))
    testImplementation(libs.adventure.api)
    testImplementation(libs.coroutines.test)
    testRuntimeOnly(libs.sqlite.jdbc)
}
