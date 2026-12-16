import studio.sculk.gradle.PublishedModules
import studio.sculk.gradle.ServerMatrix
import studio.sculk.gradle.whenAllProjectsEvaluated

plugins {
    id("sculk.library")
    id("sculk.publish")
    // Only the tests declare serializable types.
    kotlin("plugin.serialization")
}

description = "Sculk Studio Doctor at run time: checks of the live server and plugin, a /sculk doctor command, a JSON dump " +
    "and a startup summary, on the finding model the build-time Doctor uses."

kotlin {
    compilerOptions {
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-platform-api"))
    api(project(":sculk-commands"))
    // The Redactor finds secrets where a YAML reader finds them.
    implementation(libs.snakeyaml.engine)
    // The server or proxy provides Adventure; the report is rendered with it.
    compileOnly(libs.adventure.api)
    compileOnly(libs.adventure.minimessage)
    testImplementation(project(":sculk-config"))
    testImplementation(project(":sculk-testkit"))
    testImplementation(libs.coroutines.test)
    testImplementation(libs.adventure.api)
    testImplementation(libs.adventure.minimessage)
    testImplementation(libs.adventure.plain)
}

// What Sculk was tested against when this module was built: the pinned servers and plugins, never the
// canary's, and every published module's name, so a running server can be compared with them (ADR-0052).
val matrix = ServerMatrix.pinned(project)
val moduleNames = objects.listProperty<String>()
whenAllProjectsEvaluated { moduleNames.set(PublishedModules.libraries(rootProject).map { it.name }) }

val generateTestedAnchors = tasks.register("generateTestedAnchors") {
    description = "Writes the Sculk version, the pinned servers and plugins and the module names into a resource."
    fun anchor(server: ServerMatrix.Server) = "${server.version}:${server.build}:${server.java}"
    val testedPlugins = matrix.plugins.map { it.name to it.version } +
        listOf(
            "ViaVersion" to matrix.client.viaVersion,
            "packetevents" to libs.versions.packetevents.get(),
            "ProtocolLib" to libs.versions.protocollib.get(),
            // Paid plugins the suites cannot run: the version each integration is compiled against.
            "Nexo" to libs.versions.nexo.get(),
            "Oraxen" to libs.versions.oraxen.get(),
            "ItemsAdder" to libs.versions.itemsadder.api.get().substringBefore('-'),
        ).filter { (name, _) -> matrix.plugins.none { it.name.equals(name, ignoreCase = true) } }
    val values = mapOf(
        "sculk.version" to project.version.toString(),
        "paper" to matrix.paper.joinToString(",", transform = ::anchor),
        "folia" to anchor(matrix.folia),
        "canvas" to anchor(matrix.canvas),
        "velocity" to anchor(matrix.velocity),
        "plugins" to testedPlugins.joinToString(",") { (name, version) -> "$name=$version" },
    )
    val output = layout.buildDirectory.dir("generated/sculk-doctor")
    // A local, so the action captures the property and not the build script (configuration cache).
    val modules = moduleNames
    inputs.property("values", values)
    inputs.property("modules", modules)
    outputs.dir(output)
    doLast {
        val file = output.get().file("studio/sculk/doctor/tested.properties").asFile
        file.parentFile.mkdirs()
        val lines = values + ("modules" to modules.get().joinToString(","))
        file.writeText(lines.entries.joinToString("\n", postfix = "\n") { (key, value) -> "$key=$value" })
    }
}

sourceSets.main {
    resources.srcDir(generateTestedAnchors)
}
