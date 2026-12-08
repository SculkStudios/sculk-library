import studio.sculk.gradle.RegistryAliasCheck
import studio.sculk.gradle.RegistryData
import studio.sculk.gradle.serverMatrix
import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun

plugins {
    id("sculk.server-suite")
}

dependencies {
    implementation(project(":sculk-core"))
}

// Every Paper anchor boots; the floor and current anchors also run every other suite.
val paperAnchors = serverMatrix().paper
val runs = paperAnchors.mapIndexed { index, server ->
    "Paper ${server.version} on Java ${server.java}" to registerServerRun(
        "boot${server.id}",
        server,
        tasks.shadowJar.flatMap { it.archiveFile },
        port = 25601 + index,
        systemProperties = mapOf("sculk.itest.minecraft" to server.version, "sculk.itest.java" to server.java.toString()),
    )
}

registerResultsVerification(
    "verifyBoot",
    "Boots every Paper anchor and checks that sculk-core ran on the expected Minecraft and Java versions.",
    runs,
    resultsPath = "plugins/SculkBoot/results.properties",
    required = listOf("minecraft-version", "parsed-version", "java-version"),
)

// Each boot writes its registry keys; a key gone between anchors needs an alias line (sculk-registry).
val checkRegistryAliases = tasks.register<RegistryAliasCheck>("checkRegistryAliases") {
    group = "verification"
    description = "Fails when a registry key disappears between supported Paper versions without an alias."
    mustRunAfter(runs.map { it.second })
    labels = paperAnchors.map { it.version }
    dumps.from(paperAnchors.map { server -> layout.buildDirectory.file("servers/boot${server.id}/plugins/SculkBoot/registry-keys.txt") })
    aliases = rootProject.layout.projectDirectory.file("sculk-registry/src/main/resources/studio/sculk/registry/aliases.txt")
    report = layout.buildDirectory.file("registry-changes.txt")
}

tasks.named("verifyBoot") { finalizedBy(checkRegistryAliases) }

// The legacy-name and availability tables sculk-registry ships are generated from the same boots.
val registryTables = rootProject.layout.projectDirectory.dir("sculk-registry/src/main/resources/studio/sculk/registry")
fun registerRegistryData(name: String, write: Boolean, text: String) = tasks.register<RegistryData>(name) {
    group = "verification"
    description = text
    mustRunAfter(runs.map { it.second })
    labels = paperAnchors.map { it.version }
    dumps.from(paperAnchors.map { server -> layout.buildDirectory.file("servers/boot${server.id}/plugins/SculkBoot/registry-keys.txt") })
    fieldRenames.from(paperAnchors.map { server -> layout.buildDirectory.file("servers/boot${server.id}/plugins/SculkBoot/FieldRename.class") })
    tables = registryTables
    aliases = registryTables.file("aliases.txt")
    this.write = write
}

val checkRegistryData = registerRegistryData(
    "checkRegistryData",
    false,
    "Fails when sculk-registry's legacy-name or availability table differs from what the Paper anchors report.",
)
registerRegistryData("updateRegistryData", true, "Writes sculk-registry's legacy-name and availability tables from the last boot of every Paper anchor.")

tasks.named("verifyBoot") { finalizedBy(checkRegistryData) }
