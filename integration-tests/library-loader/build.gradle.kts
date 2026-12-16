import studio.sculk.gradle.registerResultsVerification
import studio.sculk.gradle.registerServerRun
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.test-plugin")
}

val generator = sourceSets.create("generator")

dependencies {
    compileOnly(libs.paper.api.floor)
    "generatorImplementation"(project(":sculk-tooling-core"))
}

// The loader as the Gradle and Maven plugins write it, with one library that is on the Central mirror alone.
val generateLoader = tasks.register<JavaExec>("generateLoader") {
    val output = layout.buildDirectory.dir("generated/sculk-loader")
    outputs.dir(output)
    classpath = generator.runtimeClasspath
    mainClass = "studio.sculk.itest.loader.GenerateLoaderKt"
    val library = "org.jetbrains.kotlin:kotlin-stdlib:${libs.versions.kotlin.get()}"
    inputs.property("library", library)
    argumentProviders.add { listOf(output.get().asFile.path, library) }
}
sourceSets.main { java.srcDir(generateLoader) }

// The plain jar: Kotlin must come from the loader, not from the jar.
val matrix = serverMatrix()
val runs = matrix.paperBounds.mapIndexed { index, server ->
    server.label to registerServerRun("libraryLoader${server.id}", server, tasks.jar.flatMap { it.archiveFile }, port = 26031 + index)
}

registerResultsVerification(
    "verifyLibraryLoader",
    "Starts a Paper plugin whose libraries a generated loader downloads, on the oldest and newest Paper anchors.",
    runs,
    resultsPath = "plugins/SculkLibraryLoader/results.properties",
    required = listOf("the-loader-supplied-the-library"),
)
