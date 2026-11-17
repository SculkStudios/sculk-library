plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio data on MySQL 8.0.19 and later: driver binding and dialect."

dependencies {
    api(project(":sculk-data"))
    // Found by class name at runtime and never shaded (ADR-0014): GPL-2.0 with the FOSS exception, and Paper provides it.
    compileOnly(libs.mysql.connector)
    testRuntimeOnly(libs.mysql.connector)
    testImplementation(libs.coroutines.test)
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}
