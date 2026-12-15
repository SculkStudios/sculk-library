plugins {
    id("sculk.library")
    id("sculk.serialization")
    id("sculk.publish")
}

description =
    "Sculk Studio data: suspend repositories generated from kotlinx.serialization descriptors, over JDBC and HikariCP (ADR-0014)."

dependencies {
    api(project(":sculk-core"))
    api(project(":sculk-coroutines"))
    // DatabaseConfig is a section of a Sculk configuration file and documents its keys with @Comment.
    api(project(":sculk-config"))
    implementation(libs.hikari)
    testImplementation(project(":sculk-data-sqlite"))
    testImplementation(project(":sculk-testkit"))
    testImplementation(libs.coroutines.test)
    testImplementation(libs.serialization.json)
    testRuntimeOnly(libs.sqlite.jdbc)
}

// The whole module is experimental (API_POLICY.md); its own code uses its own API without per-file opt-ins.
kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
        optIn.add("kotlinx.serialization.ExperimentalSerializationApi")
    }
}
