plugins {
    id("sculk.library")
    id("sculk.publish")
}

description =
    "Sculk Studio prompts: ask a player for text, a yes or no, or one of several options on the best surface the server " +
    "and client have, from a dialog down to an anvil, a sign, a menu or chat, with one answer type."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-dialogs"))
    api(project(":sculk-inventory"))
    api(project(":sculk-chat"))
    api(project(":sculk-paper"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(libs.adventure.plain)
    testImplementation(libs.coroutines.test)
}
