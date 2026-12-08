import studio.sculk.gradle.PublishedModules
import studio.sculk.gradle.whenAllProjectsEvaluated

plugins {
    `version-catalog`
    id("sculk.publish-base")
}

description = "Sculk Studio version catalog: an alias for every published Sculk module and the BOM, at one version."

// Sculk modules only: republishing Paper, Kotlin or test library versions here would fight the
// consumer's own catalog. Aliases are camel case (PublishedModules.catalogAlias).
whenAllProjectsEvaluated {
    catalog {
        versionCatalog {
            version("sculk", project.version.toString())
            library("bom", "studio.sculk", "sculk-bom").versionRef("sculk")
            library(PublishedModules.catalogAlias("sculk-paper-all"), "studio.sculk", "sculk-paper-all").versionRef("sculk")
            // The Gradle plugin is a plugin, not a library: `alias(sculkLibs.plugins.sculk)` (ADR-0049).
            plugin("sculk", "studio.sculk").versionRef("sculk")
            PublishedModules.libraries(rootProject).forEach { module ->
                library(PublishedModules.catalogAlias(module.name), "studio.sculk", module.name).versionRef("sculk")
            }
        }
    }
}
