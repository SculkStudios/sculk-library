plugins {
    id("sculk.library")
    id("sculk.serialization")
    id("sculk.publish")
    id("sculk.fuzz")
}

description = "Sculk Studio configuration: typed YAML that keeps comments and unknown keys, explains errors and reloads transactionally."

dependencies {
    api(project(":sculk-core"))
    api(project(":sculk-coroutines"))
    implementation(libs.snakeyaml.engine)
    // Only for the Key serializer, registered when Adventure is present, as it is on every server.
    compileOnly(libs.adventure.api)
    testImplementation(project(":sculk-testkit"))
}

kotlin {
    compilerOptions {
        optIn.add("kotlinx.serialization.ExperimentalSerializationApi")
    }
}
