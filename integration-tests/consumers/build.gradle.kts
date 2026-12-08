import org.gradle.internal.os.OperatingSystem
import studio.sculk.gradle.PublishedModules
import studio.sculk.gradle.mavenDistribution
import studio.sculk.gradle.whenAllProjectsEvaluated

// Proves published Sculk works for the two ways authors consume it (ADR-0048): a Gradle build through the
// BOM, the catalog and sculk-paper-all, and a Maven build importing the BOM and depending on sculk-paper-all.
// Both run against a repository holding only what this checkout published. Never part of `build`.
plugins {
    `java-base`
}

val sculkVersion = project.version.toString()
val consumerRepo = rootProject.layout.buildDirectory.dir("consumer-repo")
val work = layout.buildDirectory.dir("consumers")
val isWindows = OperatingSystem.current().isWindows
val java21 = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }
    .map { it.metadata.installationPath.asFile.absolutePath }

// The repository is rebuilt each run, so a module that stopped publishing cannot linger in it.
val cleanConsumerRepo = tasks.register<Delete>("cleanConsumerRepo") {
    delete(consumerRepo)
}
val publishForConsumers = tasks.register("publishForConsumers") {
    description = "Publishes every Sculk artifact into the build's consumer test repository."
    dependsOn(cleanConsumerRepo)
}
val paperAllMembers = objects.listProperty<String>()
whenAllProjectsEvaluated {
    rootProject.subprojects.filter { it.pluginManager.hasPlugin("sculk.publish-base") }.forEach { module ->
        // The lifecycle task does no work; each per-publication task writes the files and must wait.
        module.tasks.named { it.endsWith("PublicationToConsumerTestRepository") }.configureEach { mustRunAfter(cleanConsumerRepo) }
        publishForConsumers.configure { dependsOn(module.tasks.named("publishAllPublicationsToConsumerTestRepository")) }
    }
    paperAllMembers.set(PublishedModules.paperSide(rootProject).map { it.name })
}

// The consumer build gets this repository's verification metadata, so every third-party artifact it
// resolves is checked as strictly as here; only the freshly published studio.sculk artifacts are trusted.
val prepareGradleConsumer = tasks.register<Sync>("prepareGradleConsumer") {
    from(layout.projectDirectory.dir("gradle"))
    from(rootProject.layout.projectDirectory.file("gradle/verification-keyring.keys")) { into("gradle") }
    from(rootProject.layout.projectDirectory.file("gradle/verification-metadata.xml")) {
        into("gradle")
        filter { line ->
            if (line.trim() == "<trusted-artifacts>") {
                "$line\n         <trust group=\"studio.sculk\" reason=\"Published by this checkout moments ago.\"/>"
            } else {
                line
            }
        }
    }
    into(work.map { it.dir("gradle") })
}

val verifyGradleConsumer = tasks.register<Exec>("verifyGradleConsumer") {
    group = "sculk integration"
    description = "Builds a Gradle consumer that resolves Sculk through the BOM, the catalog and sculk-paper-all."
    dependsOn(publishForConsumers, prepareGradleConsumer)
    val dir = work.map { it.dir("gradle").asFile }
    val wrapper = rootProject.layout.projectDirectory.file(if (isWindows) "gradlew.bat" else "gradlew").asFile
    inputs.property("paperAll", paperAllMembers)
    doFirst {
        environment("JAVA_HOME", java21.get())
        commandLine(
            wrapper.absolutePath, "-p", dir.get().absolutePath, "--no-daemon", "--console=plain", "build",
            "-Psculk.version=$sculkVersion",
            "-Psculk.repository=${consumerRepo.get().asFile.toURI()}",
            "-Psculk.paperAll=${paperAllMembers.get().joinToString(",")}",
        )
    }
}

// Maven, pinned by version and checked against the SHA-512 Apache publishes for it, like every server jar.
val maven = mavenDistribution("3.10.2")

val prepareMavenConsumer = tasks.register<Sync>("prepareMavenConsumer") {
    from(layout.projectDirectory.dir("maven"))
    into(work.map { it.dir("maven") })
}

val verifyMavenConsumer = tasks.register<Exec>("verifyMavenConsumer") {
    group = "sculk integration"
    description = "Compiles a Maven consumer that imports the BOM and depends on sculk-paper-all."
    dependsOn(publishForConsumers, prepareMavenConsumer, maven.unpack)
    val dir = work.map { it.dir("maven").asFile }
    val localRepo = work.map { it.dir("m2").asFile }
    val mvn = maven.launcher
    inputs.property("paperAll", paperAllMembers)
    doFirst {
        // Maven caches snapshots by day; the local copies of Sculk go so this run reads what was just published.
        localRepo.get().resolve("studio/sculk").deleteRecursively()
        environment("JAVA_HOME", java21.get())
        workingDir(dir.get())
        commandLine(
            mvn.get(), "--batch-mode", "--strict-checksums", "--update-snapshots", "compile",
            "-Dmaven.repo.local=${localRepo.get().absolutePath}",
            "-Dsculk.version=$sculkVersion",
            "-Dsculk.repository=${consumerRepo.get().asFile.toURI()}",
        )
    }
    doLast {
        // Compiling proves a few classes linked; this proves the aggregate brought every member as a jar.
        val missing = paperAllMembers.get().filterNot { member ->
            localRepo.get().resolve("studio/sculk/$member/$sculkVersion").listFiles().orEmpty().any { it.name.endsWith(".jar") }
        }
        if (missing.isNotEmpty()) throw GradleException("Maven did not resolve these sculk-paper-all members: $missing")
        logger.lifecycle("Maven resolved all ${paperAllMembers.get().size} sculk-paper-all members.")
    }
}

tasks.register("verifyConsumers") {
    group = "sculk integration"
    description = "Builds a Gradle and a Maven consumer against freshly published Sculk artifacts."
    dependsOn(verifyGradleConsumer, verifyMavenConsumer)
}
