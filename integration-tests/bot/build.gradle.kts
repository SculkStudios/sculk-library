import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import studio.sculk.gradle.serverMatrix

// A headless Minecraft client the server suites drive from inside a test plugin (ADR-0029). It runs
// in its own JVM, so its Netty and Adventure never meet the server's. Never published.

plugins {
    id("sculk.jvm")
    id("com.gradleup.shadow")
    application
}

dependencies {
    implementation(libs.mcprotocollib)
    implementation(libs.adventure.latest.plain)
}

application {
    mainClass = "studio.sculk.itest.bot.BotMainKt"
}

// The runnable jar is the shadow jar; the plain one gets a classifier so the two never share a file.
tasks.jar {
    archiveClassifier = "plain"
}

tasks.shadowJar {
    archiveClassifier = ""
    mergeServiceFiles()
}

// The client speaks 26.3's protocol and is built with the Java that version requires.
configurations.named("compileClasspath") {
    attributes { attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25) }
}
configurations.named("runtimeClasspath") {
    attributes { attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25) }
}

// The preview client joins the pre-release Paper anchor: the same sources, built against the MCProtocolLib
// of that release, with the pre-release's protocol number baked in (Protocols.kt). Without a preview pinned
// in gradle/servers.json there is no preview client.
serverMatrix().client.preview?.let { preview ->
    val previewSources = sourceSets.create("preview")
    kotlin.sourceSets.named("preview") { kotlin.srcDir("src/main/kotlin") }
    dependencies {
        "previewImplementation"(libs.mcprotocollib.preview)
        "previewImplementation"(libs.adventure.latest.plain)
    }
    listOf("previewCompileClasspath", "previewRuntimeClasspath").forEach { name ->
        configurations.named(name) { attributes { attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25) } }
    }
    val protocolFile = tasks.register("generatePreviewProtocol") {
        description = "Writes the protocol number of ${preview.version} into the preview client."
        val output = layout.buildDirectory.dir("generated/preview-protocol")
        val protocol = preview.protocol
        inputs.property("protocol", protocol)
        outputs.dir(output)
        doLast {
            val file = output.get().file("studio/sculk/itest/bot/protocol.properties").asFile
            file.parentFile.mkdirs()
            file.writeText("protocol=$protocol\n")
        }
    }
    previewSources.resources.srcDir(protocolFile)
    tasks.register<ShadowJar>("previewShadowJar") {
        description = "Builds the test client for ${preview.version}."
        group = "build"
        archiveClassifier = "preview"
        from(previewSources.output)
        configurations = listOf(project.configurations["previewRuntimeClasspath"])
        manifest { attributes("Main-Class" to "studio.sculk.itest.bot.BotMainKt") }
        mergeServiceFiles()
    }
}
