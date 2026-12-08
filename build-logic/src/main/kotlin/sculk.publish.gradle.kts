// A published library. Every project that applies this is a library in sculk-bom and sculk-catalog
// (PublishedModules.kt), so a new module is aligned by applying it and nothing else.
plugins {
    id("sculk.publish-kotlin")
}

// Each library names itself and its version in a resource whose path is unique to it, so the runtime Doctor
// can tell which modules a plugin carries, at which versions, whether they were shaded or loaded (ADR-0052).
val moduleMarker = tasks.register("writeSculkModuleMarker") {
    description = "Writes this module's name and version into META-INF/sculk."
    val output = layout.buildDirectory.dir("generated/sculk-module-marker")
    val module = project.name
    val moduleVersion = project.version.toString()
    inputs.property("module", module)
    inputs.property("version", moduleVersion)
    outputs.dir(output)
    doLast {
        val file = output.get().file("META-INF/sculk/$module.properties").asFile
        file.parentFile.mkdirs()
        file.writeText("module=$module\nversion=$moduleVersion\n")
    }
}

plugins.withId("java") {
    extensions.getByType<SourceSetContainer>().named("main") { resources.srcDir(moduleMarker) }
}
