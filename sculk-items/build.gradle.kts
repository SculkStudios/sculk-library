plugins {
    id("sculk.paper-adapters")
    id("sculk.publish")
    id("sculk.serialization")
}

description = "Sculk Studio items: item specs compiled to data components on every Paper version, typed persistent data and custom items."

dependencies {
    api(project(":sculk-text"))
    api(libs.serialization.cbor)
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit-paper"))
}
