plugins {
    id("sculk.library")
    id("sculk.publish")
    id("sculk.adventure-latest")
    id("sculk.lincheck")
    id("sculk.fuzz")
}

description = "Sculk Studio text: themes, safe MiniMessage rendering, translations and glyph measurement."

dependencies {
    api(project(":sculk-core"))
    // The server provides Adventure. Compiling against the floor version keeps the module linkable on
    // every anchor; testAdventureLatest proves the same bytecode behaves on Adventure 5.
    compileOnly(libs.adventure.api)
    compileOnly(libs.adventure.minimessage)
    compileOnly(libs.adventure.plain)
    testImplementation(libs.adventure.api)
    testImplementation(libs.adventure.minimessage)
    testImplementation(libs.adventure.plain)
}

// CLDR's plural rules, vendored from cldr-json and turned into Kotlin at build time (ADR-0024).
val cldrPlurals = layout.projectDirectory.file("src/cldr/plurals.json")
val generatePluralRules = tasks.register<studio.sculk.gradle.GeneratePluralRules>("generatePluralRules") {
    plurals = cldrPlurals
    packageName = "studio.sculk.text"
    output = layout.buildDirectory.dir("generated/cldr/kotlin")
}

val cldrOrdinals = layout.projectDirectory.file("src/cldr/ordinals.json")
val generateOrdinalRules = tasks.register<studio.sculk.gradle.GeneratePluralRules>("generateOrdinalRules") {
    plurals = cldrOrdinals
    type = "ordinal"
    className = "CldrOrdinalRules"
    packageName = "studio.sculk.text"
    output = layout.buildDirectory.dir("generated/cldr-ordinal/kotlin")
}

kotlin.sourceSets.named("main") {
    kotlin.srcDir(generatePluralRules)
    kotlin.srcDir(generateOrdinalRules)
}

ktlint {
    filter { exclude { it.file.path.contains("generated") } }
}

// Unicode-3.0 asks for its notice to travel with the data, and the rules are derived from it.
tasks.processResources {
    from("src/cldr/LICENSE") {
        into("META-INF")
        rename { "LICENSE-unicode-cldr.txt" }
    }
}

tasks.withType<Test>().configureEach {
    inputs.file(cldrPlurals).withPathSensitivity(PathSensitivity.NONE)
    inputs.file(cldrOrdinals).withPathSensitivity(PathSensitivity.NONE)
    systemProperty("sculk.cldr.plurals", cldrPlurals.asFile.absolutePath)
    systemProperty("sculk.cldr.ordinals", cldrOrdinals.asFile.absolutePath)
}
