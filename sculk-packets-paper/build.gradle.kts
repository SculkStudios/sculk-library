plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio packets: the Paper side every packet backend shares (players, worlds, entity ids, real blocks). Not API."

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-packets-api"))
    api(project(":sculk-paper"))
    compileOnly(libs.paper.api.floor)
    testImplementation(libs.paper.api.floor)
    testImplementation(project(":sculk-testkit"))
}
