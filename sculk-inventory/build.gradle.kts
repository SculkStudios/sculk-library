plugins {
    id("sculk.paper-adapters")
    id("sculk.serialization")
    id("sculk.publish")
}

description = "Sculk Studio menus: state-driven inventory menus with diff rendering, a locked interaction policy and player-owned sessions."

dependencies {
    api(project(":sculk-items"))
    api(project(":sculk-placeholders"))
    api(project(":sculk-paper"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-config"))
    testImplementation(project(":sculk-playerdata"))
    testImplementation(project(":sculk-testkit-paper"))
}
