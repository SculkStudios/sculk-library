plugins {
    id("sculk.library")
    id("sculk.publish")
    `java-test-fixtures`
    id("sculk.lincheck")
}

description =
    "Sculk Studio caching: a suspend cache contract with expiry, remembered absences, shared loads and invalidation, and an in-memory backend."

dependencies {
    api(project(":sculk-coroutines"))

    // The contract every backend's tests run; backends depend on it with testImplementation(testFixtures(...)).
    testFixturesApi(platform(libs.junit.bom))
    testFixturesApi(libs.junit.jupiter)
    testFixturesApi(libs.coroutines.test)
    testFixturesApi(project(":sculk-testkit"))
}

// The contract tests are for Sculk's own backends; they are not part of the published artifact.
val javaComponent = components["java"] as AdhocComponentWithVariants
val fixtureVariants = setOf("testFixturesApiElements", "testFixturesRuntimeElements", "testFixturesSourcesElements")
configurations.matching { it.name in fixtureVariants }.configureEach {
    javaComponent.withVariantsFromConfiguration(this) { skip() }
}

// The whole module is experimental (API_POLICY.md); its own code uses its own API without per-file opt-ins.
kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}
