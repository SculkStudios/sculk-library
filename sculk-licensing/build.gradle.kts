plugins {
    id("sculk.library")
    id("sculk.publish")
}

description = "Sculk Studio licence checks at startup, offline leases, automatic renewal and Doctor diagnostics."

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-platform-api"))
    implementation(project(":sculk-config"))
    implementation(libs.serialization.json)
    testImplementation(project(":sculk-testkit"))
}

// A constant survives shading and relocation into the plugin's jar.
val generateLicensingVersion = tasks.register("generateLicensingVersion") {
    val moduleVersion = project.version.toString()
    val output = layout.buildDirectory.dir("generated/licensing-version/kotlin")
    inputs.property("moduleVersion", moduleVersion)
    outputs.dir(output)
    doLast {
        require(moduleVersion.matches(Regex("[A-Za-z0-9._+-]+")))
        val file = output.get().file("studio/sculk/licensing/LicenseVersion.kt").asFile
        file.parentFile.mkdirs()
        file.writeText("package studio.sculk.licensing\n\ninternal const val LICENSE_VERSION = \"$moduleVersion\"\n")
    }
}

kotlin.sourceSets.named("main") { kotlin.srcDir(generateLicensingVersion) }

tasks.withType<Test>().configureEach {
    systemProperty("sculk.licensing.version", project.version.toString())
}
