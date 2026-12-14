plugins {
    id("sculk.example")
}

kotlin {
    compilerOptions {
        // Player data, leaderboards, regions, votes and shared boss bars are experimental; this opts the whole example in once.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    compileOnly(libs.paper.api.floor)
    implementation(project(":sculk-paper"))
    implementation(project(":sculk-config"))
    implementation(project(":sculk-commands-paper"))
    implementation(project(":sculk-placeholders"))
    implementation(project(":sculk-presentation"))
    implementation(project(":sculk-playerdata-paper"))
    implementation(project(":sculk-data-sqlite"))
    implementation(project(":sculk-leaderboards"))
    implementation(project(":sculk-profiles-paper"))
    implementation(project(":sculk-regions"))
    implementation(project(":sculk-votifier-paper"))
    testImplementation(project(":sculk-testkit"))
    testImplementation(libs.paper.api.floor)
}
