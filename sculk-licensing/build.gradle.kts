plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio licence checks for signed responses and stored leases."

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    implementation(project(":sculk-core"))
    implementation(libs.serialization.json)
}
