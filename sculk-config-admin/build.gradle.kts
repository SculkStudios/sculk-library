plugins {
    id("sculk.library")
    id("sculk.serialization")
    id("sculk.publish")
}

description = "Sculk Studio config admin: an in-game editor for a typed configuration, as a chest menu or a dialog."

dependencies {
    api(project(":sculk-config"))
    api(project(":sculk-dialogs"))
    api(project(":sculk-inventory"))
    api(project(":sculk-prompts"))
    api(project(":sculk-permissions"))
    api(project(":sculk-paper"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(libs.coroutines.test)
}
