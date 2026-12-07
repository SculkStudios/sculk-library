import studio.sculk.gradle.PublishedModules
import studio.sculk.gradle.whenAllProjectsEvaluated

plugins {
    `java-platform`
    id("sculk.publish-base")
}

description = "Sculk Studio BOM: one version for every published Sculk module, for Gradle platforms and Maven imports."

// Only api constraints: a Maven BOM has no api/runtime split, so a runtime constraint would be lost there
// and behave differently for Gradle consumers. The list is every project that applies sculk.publish.
whenAllProjectsEvaluated {
    dependencies {
        constraints {
            PublishedModules.libraries(rootProject).forEach { api(project(it.path)) }
            api(project(":sculk-paper-all"))
        }
    }
}

// Maven matches a managed version by type as well as coordinates, and sculk-paper-all has no jar, so its
// entry must say pom or a consumer's <type>pom</type> dependency finds no version. Gradle constraints cannot.
publishing.publications.withType<MavenPublication>().configureEach {
    pom.withXml {
        val managed = asElement().getElementsByTagName("dependency")
        for (index in 0 until managed.length) {
            val dependency = managed.item(index) as org.w3c.dom.Element
            if (dependency.getElementsByTagName("artifactId").item(0).textContent == "sculk-paper-all") {
                dependency.appendChild(dependency.ownerDocument.createElement("type")).textContent = "pom"
            }
        }
    }
}
