plugins {
    id("sculk.paper-adapters")
    id("sculk.publish")
    id("sculk.serialization")
}

description = "Sculk Studio items: item specs compiled to data components on every Paper version, typed persistent data and custom items."

dependencies {
    api(project(":sculk-text"))
    // Item names in configuration resolve through the registry names; specs read from config files.
    api(project(":sculk-registry"))
    api(project(":sculk-config"))
    api(libs.serialization.cbor)
    // Custom items are a per-plugin service of the runtime.
    api(project(":sculk-paper"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit-paper"))
    testImplementation(libs.coroutines.test)
}
