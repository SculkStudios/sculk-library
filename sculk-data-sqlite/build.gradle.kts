plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio data on SQLite: one connection to a file, with a write-ahead log and a busy timeout."

dependencies {
    api(project(":sculk-data"))
    // Found by class name at runtime and never shaded (ADR-0014); Paper provides it.
    compileOnly(libs.sqlite.jdbc)
    testRuntimeOnly(libs.sqlite.jdbc)
    testImplementation(libs.coroutines.test)
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}
