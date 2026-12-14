plugins {
    id("sculk.library")
    id("sculk.publish-kotlin")
}

description = "Sculk Studio code generation: a KSP2 processor that compiles sculk-codegen-annotations declarations into " +
    "the command specs and event registrations the Kotlin DSL builds, failing the build on an invalid declaration."

dependencies {
    // The stability markers only; they are binary-retained, so nothing of sculk-core runs in the processor.
    compileOnly(project(":sculk-core"))
    // KSP's processor API (Apache-2.0); KSP provides it to the processor at build time.
    implementation(libs.ksp.api)
    testImplementation(libs.ksp.aa.embeddable)
    testImplementation(libs.ksp.common.deps)
    // What the sources under test compile against, handed to KSP as libraries.
    testImplementation(project(":sculk-codegen-annotations"))
    testImplementation(project(":sculk-commands"))
    testImplementation(project(":sculk-events"))
    testImplementation(libs.adventure.api)
}

tasks.withType<Test>().configureEach {
    // Each test runs KSP2's analysis in process; the default heap is enough for small sources, not for many in a row.
    maxHeapSize = "1g"
}
