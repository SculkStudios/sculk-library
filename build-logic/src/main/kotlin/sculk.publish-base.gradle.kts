// Coordinates, POM metadata, signing and the Central Portal target shared by every published artifact,
// including the BOM, the version catalog and sculk-paper-all, which carry no code. Code modules apply
// sculk.publish, which adds sources, Dokka javadoc and the licence gate on top of this.
plugins {
    id("com.vanniktech.maven.publish")
}

publishing {
    repositories {
        // A repository private to this build, so the consumer checks in integration-tests/consumers
        // resolve only what this checkout published and never a stale artifact from ~/.m2.
        maven {
            name = "consumerTest"
            url = uri(rootProject.layout.buildDirectory.dir("consumer-repo"))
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
