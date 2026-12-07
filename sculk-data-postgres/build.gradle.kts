plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio data on PostgreSQL: driver binding and dialect."

dependencies {
    api(project(":sculk-data"))
    // Found by class name at runtime and never shaded (ADR-0014); loaded through the plugin's libraries.
    compileOnly(libs.postgresql)
    testRuntimeOnly(libs.postgresql)
    testImplementation(libs.coroutines.test)
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}
