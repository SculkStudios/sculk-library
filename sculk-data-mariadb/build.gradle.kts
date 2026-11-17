plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio data on MariaDB: driver binding and dialect."

dependencies {
    api(project(":sculk-data"))
    // Found by class name at runtime and never shaded (ADR-0014): LGPL-2.1, loaded through the plugin's libraries.
    compileOnly(libs.mariadb.jdbc)
    testRuntimeOnly(libs.mariadb.jdbc)
    testImplementation(libs.coroutines.test)
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}
