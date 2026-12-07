// The backend half of the Paper and Velocity network suite: a Paper plugin the proxy suite starts on
// a real Paper server behind the proxy (integration-tests/velocity). Never published.

plugins {
    id("sculk.test-plugin")
    kotlin("plugin.serialization")
}

dependencies {
    compileOnly(libs.paper.api.floor)
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-network"))
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}
