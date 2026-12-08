import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import studio.sculk.gradle.PublishedModules
import studio.sculk.gradle.whenAllProjectsEvaluated

plugins {
    id("sculk.library")
    id("sculk.publish-kotlin")
}

description = "Sculk Studio author tooling core: plugin metadata, the Paper library loader source, module facts and " +
    "the Doctor check catalogue, shared by the Gradle and Maven plugins. No build-tool API."

// This code runs inside Gradle's plugin class loader, where Gradle's embedded Kotlin standard library
// wins; Gradle 9.7 and later read language level 2.2, so nothing newer may be compiled in (ADR-0049).
kotlin {
    compilerOptions {
        languageVersion = KotlinVersion.KOTLIN_2_2
        apiVersion = KotlinVersion.KOTLIN_2_2
        // The finding model in sculk-core is experimental and shared with the runtime Doctor (ADR-0052).
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    // The Doctor's finding model, shared with the runtime Doctor; only plain value types are reached, so it
    // loads under the Kotlin standard library Gradle supplies.
    api(project(":sculk-core"))
    testImplementation(libs.snakeyaml.engine)
    testImplementation(libs.serialization.json)
}

// The module facts come from the build that publishes the modules, at the same version (PublishedModules).
val moduleTable = objects.property<String>()
whenAllProjectsEvaluated { moduleTable.set(PublishedModules.moduleTable(rootProject)) }

val generateModuleTable = tasks.register("generateModuleTable") {
    description = "Writes the published Sculk modules and what each compiles against into a resource."
    val output = layout.buildDirectory.dir("generated/sculk-module-table")
    inputs.property("table", moduleTable)
    outputs.dir(output)
    doLast {
        val file = output.get().file("studio/sculk/tooling/modules.tsv").asFile
        file.parentFile.mkdirs()
        file.writeText(moduleTable.get())
    }
}

sourceSets.main {
    resources.srcDir(generateModuleTable)
}
