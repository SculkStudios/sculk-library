// Proves sculk-codegen-ksp through the KSP Gradle plugin authors apply: annotated commands and listeners are
// compiled by the real processor, and the tests compare what they produce with the same declarations in the DSL.
plugins {
    id("sculk.jvm")
    id("com.google.devtools.ksp")
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    // Source-retained: nothing of it is needed once compiled.
    compileOnly(project(":sculk-codegen-annotations"))
    implementation(project(":sculk-commands"))
    implementation(project(":sculk-events"))
    compileOnly(libs.adventure.api)
    ksp(project(":sculk-codegen-ksp"))
    testImplementation(project(":sculk-testkit"))
    testImplementation(libs.coroutines.test)
    testImplementation(libs.adventure.api)
    testImplementation(libs.adventure.minimessage)
    testImplementation(libs.adventure.plain)
}
