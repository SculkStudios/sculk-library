// The API reference on the docs site: every published module in one Dokka site, copied into the
// Astro site by syncApiReference before it builds.
plugins {
    id("org.jetbrains.dokka")
}

// The same list as the BOM (PublishedModules): the code modules, not the BOM, catalog or aggregate.
// The build tooling stays out (ADR-0049): sculk-tooling-core is @SculkInternal apart from the enums
// the build plugins' DSL takes, which the Gradle plugin and publishing guides document.
subprojects.forEach { module ->
    module.pluginManager.withPlugin(studio.sculk.gradle.PublishedModules.LIBRARY_PLUGIN) {
        dependencies.add("dokka", dependencies.project(mapOf("path" to module.path)))
    }
}

dokka {
    moduleName = "Sculk Studio"
    pluginsConfiguration.html {
        customStyleSheets.from(layout.projectDirectory.file("docs/dokka/sculk.css"))
        homepageLink = "https://docs.sculk.studio/"
        footerMessage = "Sculk Studio is MIT licensed. Not an official Minecraft product."
    }
}

tasks.register<Sync>("syncApiReference") {
    group = "documentation"
    description = "Generates the API reference and copies it into the docs site at docs/public/api."
    from(tasks.named("dokkaGeneratePublicationHtml"))
    into(layout.projectDirectory.dir("docs/public/api"))
}
