import org.cyclonedx.gradle.CyclonedxDirectTask
import org.cyclonedx.model.ExternalReference
import studio.sculk.gradle.StripSbomTimestamp

// Coordinates, POM metadata, signing and the Central Portal target shared by every published artifact,
// including the BOM, the version catalog and sculk-paper-all, which carry no code. Code modules apply
// sculk.publish, which adds sources, Dokka javadoc and the licence gate on top of this. The root's
// sculk.release gathers every project that applies this into one Central bundle and one aggregate SBOM.
plugins {
    id("com.vanniktech.maven.publish")
    id("com.gradleup.nmcp")
}

// Gradle 9's defaults, stated because a release must rebuild byte for byte (writeReleaseChecksums).
tasks.withType<AbstractArchiveTask>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

// What this artifact puts on a consumer's runtime classpath (`classpath` is java-platform's), not the
// compileOnly platform APIs the server provides. No serial number, build URL or Git remote, so the
// SBOM is as reproducible as the jar it describes.
val sbom = tasks.named<CyclonedxDirectTask>("cyclonedxDirectBom") {
    doLast(StripSbomTimestamp)
    includeConfigs = listOf("runtimeClasspath", "classpath")
    includeBomSerialNumber = false
    includeBuildSystem = false
    failOnUnresolvedDependencies = true
    externalReferences = listOf(
        ExternalReference().apply {
            type = ExternalReference.Type.VCS
            url = "https://github.com/SculkStudios/sculk-library"
        },
    )
}

// The main publication only: the Gradle plugin's publications also go to the Plugin Portal, which refuses
// a JSON classifier, so its SBOM travels in the aggregate.
publishing.publications.withType<MavenPublication>().matching { it.name == "maven" }.configureEach {
    artifact(sbom.flatMap { it.jsonOutput }) {
        classifier = "cyclonedx"
        extension = "json"
        builtBy(sbom)
    }
}

publishing {
    repositories {
        // A repository private to this build, so the consumer checks in integration-tests/consumers
        // resolve only what this checkout published and never a stale artifact from ~/.m2.
        maven {
            name = "consumerTest"
            url = uri(rootProject.layout.buildDirectory.dir("consumer-repo"))
        }
        // The release workflow's checkout of repo.sculk.studio (ADR-0062). A file repository, so Gradle merges each
        // artifact's maven-metadata.xml with the versions already there and writes every checksum beside each file.
        providers.gradleProperty("sculk.release.repository").orNull?.let { directory ->
            maven {
                name = "sculkRelease"
                url = uri(rootProject.file(directory))
            }
        }
    }
}

mavenPublishing {
    publishToMavenCentral(automaticRelease = true)
    // Signing keys exist only in the release environment, so snapshots publish unsigned. A release
    // without a key fails here rather than uploading files Central would reject.
    val hasSigningKey = providers.gradleProperty("signingInMemoryKey").isPresent
    val releaseVersion = project.version.toString()
    if (hasSigningKey) {
        signAllPublications()
    } else if (!releaseVersion.endsWith("-SNAPSHOT")) {
        tasks.named { "MavenCentral" in it }.configureEach {
            doFirst { throw GradleException("Release $releaseVersion must be signed; set signingInMemoryKey.") }
        }
    }
    pom {
        name = project.name
        description = provider { project.description ?: "Sculk Studio module ${project.name}" }
        url = "https://github.com/SculkStudios/sculk-library"
        inceptionYear = "2026"
        licenses {
            license {
                name = "MIT License"
                url = "https://opensource.org/licenses/MIT"
                distribution = "repo"
            }
        }
        developers {
            developer {
                id = "sculkstudios"
                name = "Sculk Studios"
                url = "https://github.com/SculkStudios"
            }
        }
        scm {
            url = "https://github.com/SculkStudios/sculk-library"
            connection = "scm:git:https://github.com/SculkStudios/sculk-library.git"
            developerConnection = "scm:git:ssh://git@github.com/SculkStudios/sculk-library.git"
        }
    }
}
