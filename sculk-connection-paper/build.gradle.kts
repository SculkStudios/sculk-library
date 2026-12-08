plugins {
    id("sculk.paper-adapters")
    id("sculk.publish")
}

description =
    "Sculk Studio connections on Paper and Folia: login gates over AsyncPlayerPreLoginEvent, configuration steps, spawn location, " +
    "cookies, transfers, server links, client facts and server-list pings, each on the newest event the server has (ADR-0055)."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-connection"))
    api(project(":sculk-paper"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(libs.coroutines.test)
}
