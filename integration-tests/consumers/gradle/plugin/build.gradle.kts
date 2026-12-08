// The Sculk Gradle plugin applied as the docs show it, its marker resolved through pluginManagement alone, beside
// the catalog the settings import: a catalog named `sculk` would clash with this `sculk { }` extension.
plugins {
    id("studio.sculk") version "@SCULK_VERSION@"
}

dependencies {
    "compileOnly"("io.papermc.paper:paper-api:@PAPER_API@")
}

sculk {
    flavour = studio.sculk.tooling.PluginFlavour.PAPER
    mainClass = "consumer.plugin.ConsumerPlugin"
    modules("paper", "config")
}

// The plugin resolved its BOM and modules and wrote the loader the server runs to download them.
val loaderSource = layout.buildDirectory.file("generated/sculk/loader/consumer/plugin/SculkLibraryLoader.java")
val checkLoader = tasks.register("checkLoader") {
    dependsOn("generateSculkLoader")
    doLast {
        val text = loaderSource.get().asFile.readText()
        if ("\"studio.sculk:sculk-config:@SCULK_VERSION@\"," !in text) throw GradleException("The generated loader lacks sculk-config:\n$text")
        logger.lifecycle("studio.sculk @SCULK_VERSION@ resolved through pluginManagement and generated the library loader.")
    }
}
tasks.named("build") { dependsOn(checkLoader) }
