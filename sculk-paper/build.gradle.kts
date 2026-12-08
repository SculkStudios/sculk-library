plugins {
    id("sculk.paper-adapters")
    id("sculk.publish")
}

description = "Sculk Studio runtime for Paper and Folia: execution ownership, lifecycle and capabilities."

dependencies {
    api(project(":sculk-platform-api"))
    api(project(":sculk-events"))
    api(project(":sculk-permissions"))
    // Click callbacks implement the neutral ClickCallbacks of sculk-text.
    api(project(":sculk-text"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
