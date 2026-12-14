plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio code generation annotations: commands and event listeners declared with annotations, " +
    "compiled by sculk-codegen-ksp into the specs the Kotlin DSL builds. Source-retained; nothing runs at run time."

dependencies {
    // The stability markers on every annotation here.
    api(project(":sculk-core"))
}
