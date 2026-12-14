import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import studio.sculk.gradle.PublishedModules
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.library")
    id("sculk.publish-kotlin")
}

description = "Sculk Studio author tooling core: plugin metadata, the Paper library loader source, module facts and " +
    "the Doctor check catalogue, shared by the Gradle and Maven plugins. No build-tool API."

// This code runs inside Gradle's plugin class loader, where Gradle's embedded Kotlin standard library
// (2.4.0 on Gradle 9.7) wins, and build scripts read metadata at language level 2.2, which accepts 2.3 and
// nothing newer (ADR-0049). Kotlin 2.5 no longer compiles at 2.2.
kotlin {
    compilerOptions {
        languageVersion = KotlinVersion.KOTLIN_2_3
        apiVersion = KotlinVersion.KOTLIN_2_3
        // The finding model in sculk-core is experimental and shared with the runtime Doctor (ADR-0052).
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    // The Doctor's finding model, shared with the runtime Doctor; only plain value types are reached, so it
    // loads under the Kotlin standard library Gradle supplies.
    api(project(":sculk-core"))
    // The pack model, format table and version rules the runtime shares (ADR-0059); compiled for Gradle's Kotlin too.
    api(project(":sculk-resourcepack-model"))
    // Reads compiled plugins for the compatibility report (BSD-3-Clause; Shadow already puts it on the Gradle plugin's classpath).
    implementation(libs.asm)
    testImplementation(libs.snakeyaml.engine)
    testImplementation(libs.serialization.json)
}

// The module facts come from the build that publishes the modules, at the same version (PublishedModules).
// Read when the task runs, not in a projectsEvaluated callback: sculk-velocity-runtime declares its modules in
// one of its own, and callbacks run in no order this build controls.
val moduleTable = objects.property<String>()
moduleTable.set(provider { PublishedModules.moduleTable(rootProject) })

val generateModuleTable = tasks.register("generateModuleTable") {
    description = "Writes the published Sculk modules and what each compiles against into a resource."
    val output = layout.buildDirectory.dir("generated/sculk-module-table")
    // A local, so the action captures the property and not the build script (configuration cache).
    val table = moduleTable
    inputs.property("table", table)
    outputs.dir(output)
    doLast {
        val file = output.get().file("studio/sculk/tooling/modules.tsv").asFile
        file.parentFile.mkdirs()
        file.writeText(table.get())
    }
}

// The Paper API index scanPaperApi writes from the pinned anchors, so the compatibility report needs no
// network where it runs (ADR-0051).
val paperApiIndex = configurations.create("paperApiIndex") {
    isCanBeConsumed = false
    isCanBeResolved = true
}
dependencies {
    paperApiIndex(project(path = ":tooling:compatibility", configuration = "paperApiIndex"))
}
val bundlePaperApiIndex = tasks.register<Sync>("bundlePaperApiIndex") {
    description = "Copies the Paper API index into the tooling core's resources."
    from(paperApiIndex)
    into(layout.buildDirectory.dir("generated/sculk-paper-api-index/studio/sculk/tooling/compat"))
    rename { "paper-api-index.tsv" }
}

// The versions a generated project pins (ADR-0060): the ones this build compiles and tests Sculk with.
val generateInitVersions = tasks.register("generateInitVersions") {
    description = "Writes the versions the project generator pins into a resource."
    val values = mapOf(
        "sculk" to project.version.toString(),
        "kotlin" to libs.versions.kotlin.get(),
        "paperApi" to libs.versions.paper.floor.get(),
        "velocityApi" to libs.versions.velocity.get(),
        "junit" to libs.versions.junit.get(),
        // The foojay resolver this repository's settings.gradle.kts applies.
        "foojay" to "1.0.0",
    )
    val output = layout.buildDirectory.dir("generated/sculk-init-versions")
    inputs.property("values", values)
    outputs.dir(output)
    doLast {
        val file = output.get().file("studio/sculk/tooling/init/versions.properties").asFile
        file.parentFile.mkdirs()
        file.writeText(values.entries.joinToString("\n", postfix = "\n") { (key, value) -> "$key=$value" })
    }
}

sourceSets.main {
    resources.srcDir(generateModuleTable)
    resources.srcDir(generateInitVersions)
    resources.srcDir(files(layout.buildDirectory.dir("generated/sculk-paper-api-index")).builtBy(bundlePaperApiIndex))
}

// The pack-format table must name every pinned Paper anchor; the test reads the anchors from here.
tasks.withType<Test>().configureEach {
    val anchors = serverMatrix().paper.map { it.version }
    inputs.property("paperAnchors", anchors)
    systemProperty("sculk.paperAnchors", anchors.joinToString(","))
}
