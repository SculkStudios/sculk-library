plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio licence checks at startup, offline leases, automatic renewal and Doctor diagnostics."

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-platform-api"))
    implementation(project(":sculk-config"))
    implementation(libs.serialization.json)
    testImplementation(project(":sculk-testkit"))
}
