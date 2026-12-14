plugins {
    id("sculk.library")
    id("sculk.publish")
    `java-test-fixtures`
}

description = "Sculk Studio leaderboards: named boards ranking players or any key by score, in memory or in SQL, " +
    "with daily, weekly and monthly periods, refreshed snapshots and placeholders for HUDs and holograms."

// The whole module is experimental (API_POLICY.md); its own code uses its own API without per-file opt-ins.
kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-data"))
    api(project(":sculk-placeholders"))
    // The server or proxy provides Adventure; placeholders reach MiniMessage as tag resolvers.
    compileOnly(libs.adventure.api)
    compileOnly(libs.adventure.minimessage)

    // The store contract every backend's tests run; backends depend on it with testImplementation(testFixtures(...)).
    testFixturesApi(platform(libs.junit.bom))
    testFixturesApi(libs.junit.jupiter)
    testFixturesApi(libs.coroutines.test)
    testFixturesApi(project(":sculk-testkit"))
    testFixturesCompileOnly(libs.adventure.api)

    testImplementation(project(":sculk-data-sqlite"))
    testImplementation(libs.adventure.api)
    testImplementation(libs.adventure.minimessage)
    testImplementation(libs.adventure.plain)
    testRuntimeOnly(libs.sqlite.jdbc)
}

// The contract tests are for Sculk's own backends; they are not part of the published artifact.
val javaComponent = components["java"] as AdhocComponentWithVariants
val fixtureVariants = setOf("testFixturesApiElements", "testFixturesRuntimeElements", "testFixturesSourcesElements")
configurations.matching { it.name in fixtureVariants }.configureEach {
    javaComponent.withVariantsFromConfiguration(this) { skip() }
}
