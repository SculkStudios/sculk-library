import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import studio.sculk.gradle.serverMatrix

plugins {
    id("sculk.library")
    id("sculk.publish")
    id("sculk.fuzz")
}

description = "Sculk Studio resource pack model: typed item model definitions, models, atlases, fonts, glyphs, " +
    "equipment, sounds and language files, a pack builder with merging and conflict detection, the pack format " +
    "table and version rules. No platform API, so the Gradle plugin and a running server share it (ADR-0059)."

// The Gradle plugin loads this module with Gradle's embedded Kotlin standard library, and from Gradle 9.7 on
// build scripts read metadata at language level 2.2, which accepts 2.3 and nothing newer (ADR-0049).
kotlin {
    compilerOptions {
        languageVersion = KotlinVersion.KOTLIN_2_3
        apiVersion = KotlinVersion.KOTLIN_2_3
        // The whole module is experimental (API_POLICY.md), so its own uses of its API need no opt-in at each site.
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    api(project(":sculk-core"))
}

// The pack format table is data: one row per Minecraft version, turned into Kotlin at build time so no
// resource has to be found through a class loader inside Gradle.
val formatTable = layout.projectDirectory.file("src/data/pack-formats.tsv")
val generatePackFormatTable = tasks.register("generatePackFormatTable") {
    description = "Writes PackFormatTable from src/data/pack-formats.tsv."
    val output = layout.buildDirectory.dir("generated/pack-formats/kotlin")
    inputs.file(formatTable).withPathSensitivity(PathSensitivity.NONE)
    outputs.dir(output)
    val table = formatTable.asFile
    doLast {
        val rows = table.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.map { line ->
            val cells = line.split('\t')
            require(cells.size == 4) { "pack-formats.tsv: four tab-separated cells per row, not '$line'" }
            val (version, format, anchored, source) = cells
            require(Regex("""\d+(\.\d+){1,2}""").matches(version)) { "pack-formats.tsv: bad version '$version'" }
            require(Regex("""\d+(\.\d+)?""").matches(format)) { "pack-formats.tsv: bad format '$format'" }
            require(anchored == "anchored" || anchored == "not-anchored") { "pack-formats.tsv: anchored or not-anchored, not '$anchored'" }
            require(Regex("""[A-Za-z0-9 .,:/()_-]+""").matches(source)) { "pack-formats.tsv: bad source '$source'" }
            val major = format.substringBefore('.')
            val minor = if ('.' in format) format.substringAfter('.') else "0"
            "        PackFormatTable.Row(\"$version\", PackFormatNumber($major, $minor), ${anchored == "anchored"}, \"$source\"),"
        }
        val file = output.get().file("studio/sculk/resourcepack/model/PackFormatRows.kt").asFile
        file.parentFile.mkdirs()
        file.writeText(
            "// Generated from src/data/pack-formats.tsv by generatePackFormatTable. Do not edit.\n" +
                "package studio.sculk.resourcepack.model\n\n" +
                "internal object PackFormatRows {\n" +
                "    val ROWS: List<PackFormatTable.Row> = listOf(\n" +
                rows.joinToString("\n", postfix = "\n") +
                "    )\n" +
                "}\n",
        )
    }
}

kotlin.sourceSets.named("main") { kotlin.srcDir(generatePackFormatTable) }

ktlint {
    filter { exclude { it.file.path.contains("generated") } }
}

// The table must hold every pinned Paper anchor, marked anchored; the test reads the anchors from here.
tasks.withType<Test>().configureEach {
    val anchors = serverMatrix().paper.map { it.version }
    inputs.property("paperAnchors", anchors)
    systemProperty("sculk.paperAnchors", anchors.joinToString(","))
}
