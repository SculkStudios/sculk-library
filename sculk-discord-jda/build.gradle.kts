plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio Discord on JDA: the sculk-discord message tree, commands and interactions over a JDA gateway."

dependencies {
    api(project(":sculk-discord"))
    // Apache-2.0, but it reaches LGPL-2.1 through trove4j and brings OkHttp, Jackson and Kotlin of its own, which a
    // plugin must not shade (LICENSING.md); consumers load it through Paper's library loader. Audio is not used.
    compileOnly(libs.jda) {
        exclude(group = "club.minnced")
        exclude(group = "com.google.crypto.tink")
    }
    testImplementation(libs.jda) {
        exclude(group = "club.minnced")
        exclude(group = "com.google.crypto.tink")
    }
    testImplementation(project(":sculk-testkit"))
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}
