plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio caching on Caffeine: the sculk-cache contract with Caffeine's eviction and expiry."

dependencies {
    api(project(":sculk-cache"))
    // Apache-2.0 and on the licence allow-list; no Caffeine type appears in the public API.
    implementation(libs.caffeine)
    testImplementation(testFixtures(project(":sculk-cache")))
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}
