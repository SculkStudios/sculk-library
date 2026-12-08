import org.gradle.internal.os.OperatingSystem
import studio.sculk.gradle.PublishedModules
import studio.sculk.gradle.mavenDistribution
import studio.sculk.gradle.whenAllProjectsEvaluated
import javax.inject.Inject

// Proves published Sculk works for the two ways authors consume it (ADR-0048): a Gradle build through the
// BOM, the catalog and sculk-paper-all, with a Kotlin module on the oldest Kotlin Sculk supports, and a Maven
// build importing the BOM and depending on sculk-paper-all.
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
    // Locals, here and below, so the actions capture values and not the build script (configuration cache).
    val sculkVersion = sculkVersion
    val consumerRepo = consumerRepo
    val java21 = java21
    val paperAllMembers = paperAllMembers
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
    val sculkVersion = sculkVersion
    val consumerRepo = consumerRepo
    val java21 = java21
    val paperAllMembers = paperAllMembers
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

// The project generator (ADR-0060): sculkInit renders each template into an empty directory whose settings apply
// only studio.sculk.init, then the generated project's own wrapper builds it, tests and Doctor included. Sculk
// comes from a local Maven repository laid out as publishToMavenLocal writes one, the generated settings' only
// source for studio.sculk while Sculk is a snapshot. Never part of `build`.
abstract class GenerateAndBuild @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:Input abstract val arguments: ListProperty<String>

    @get:Input abstract val sculkVersion: Property<String>

    @get:Input abstract val expectedJars: ListProperty<String>

    @get:Internal abstract val directory: DirectoryProperty

    @get:Internal abstract val mavenLocal: DirectoryProperty

    @get:Internal abstract val wrapper: RegularFileProperty

    @get:Input abstract val javaHome: Property<String>

    @get:Input abstract val javaInstallations: Property<String>

    @get:Input abstract val windows: Property<Boolean>

    @TaskAction
    fun run() {
        val dir = directory.get().asFile
        dir.deleteRecursively()
        dir.mkdirs()
        dir.resolve("settings.gradle.kts").writeText(
            """
            pluginManagement {
                repositories {
                    exclusiveContent {
                        forRepository { mavenLocal() }
                        filter { includeGroupAndSubgroups("studio.sculk") }
                    }
                    gradlePluginPortal()
                }
            }
            plugins {
                id("studio.sculk.init") version "${sculkVersion.get()}"
            }
            """.trimIndent() + "\n",
        )
        val common = listOf(
            "--no-daemon",
            "--console=plain",
            "--max-workers=2",
            "-Dmaven.repo.local=${mavenLocal.get().asFile.absolutePath}",
            "-Dorg.gradle.java.installations.paths=${javaInstallations.get()}",
        )
        gradle(dir, wrapper.get().asFile.absolutePath, common + "sculkInit" + arguments.get())
        val generated = dir.resolve(if (windows.get()) "gradlew.bat" else "gradlew")
        if (!generated.isFile) throw GradleException("sculkInit did not write the Gradle wrapper into $dir.")
        generated.setExecutable(true)
        // A freshly generated project must build without a single deprecation warning.
        gradle(dir, generated.absolutePath, common + listOf("build", "--warning-mode=fail"))
        val missing = expectedJars.get().filterNot { dir.resolve(it).isFile }
        if (missing.isNotEmpty()) throw GradleException("The generated build did not produce $missing.")
        // The agent files sculkInit writes are already current, so refreshing them must change nothing.
        val agents = dir.resolve("AGENTS.md").readText()
        gradle(dir, generated.absolutePath, common + listOf("sculkAgentFiles", "--warning-mode=fail"))
        if (dir.resolve("AGENTS.md").readText() != agents) {
            throw GradleException("sculkAgentFiles rewrote the AGENTS.md sculkInit wrote in $dir.")
        }
        logger.lifecycle("Generated and built ${dir.name}: ${expectedJars.get().joinToString()}")
    }

    private fun gradle(dir: File, launcher: String, args: List<String>) {
        exec.exec {
            environment("JAVA_HOME", javaHome.get())
            workingDir(dir)
            commandLine(listOf(launcher) + args)
        }
    }
}

val generatorRepo = work.map { it.dir("generator-m2") }
val java25 = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(25) }
    .map { it.metadata.installationPath.asFile.absolutePath }

// The test repository holds unique snapshots; publishToMavenLocal writes plain -SNAPSHOT files, the shape
// Gradle's mavenLocal() reads (it ignores maven-metadata.xml), so the copy is renamed into that shape.
val prepareGeneratorRepo = tasks.register<Sync>("prepareGeneratorRepo") {
    dependsOn(publishForConsumers)
    val unique = Regex.escape(sculkVersion.removeSuffix("-SNAPSHOT")) + "-\\d{8}\\.\\d{6}-\\d+"
    val plain = sculkVersion
    from(consumerRepo) {
        include("studio/sculk/**")
        exclude("**/maven-metadata*", "**/*.md5", "**/*.sha1", "**/*.sha256", "**/*.sha512", "**/*.asc")
        filesMatching("**/*.module") { filter { line -> line.replace(Regex(unique), plain) } }
        rename { name -> name.replace(Regex(unique), plain) }
    }
    into(generatorRepo)
}

// Template, the sculkInit options, and the jars its build must produce.
val generatedTemplates = mapOf(
    "paper" to (listOf("--name=Hello", "--group=com.example", "--platform=paper") to listOf("build/libs/hello-1.0.0.jar")),
    "folia" to (
        listOf("--name=Regions", "--group=com.example", "--platform=folia", "--metadata=plugin-yml", "--modules=config") to
            listOf("build/libs/regions-1.0.0.jar")
        ),
    "velocity" to (
        listOf("--name=Hub", "--group=net.example", "--platform=velocity", "--modules=config") to listOf("build/libs/hub-1.0.0.jar")
        ),
    "network" to (
        listOf("--name=Net", "--group=com.example", "--platform=network", "--modules=config,inventory") to
            listOf("paper/build/libs/paper-1.0.0.jar", "velocity/build/libs/velocity-1.0.0.jar")
        ),
)

val generatedChecks = generatedTemplates.map { (template, spec) ->
    tasks.register<GenerateAndBuild>("verifyGenerated${template.replaceFirstChar(Char::uppercase)}") {
        group = "sculk integration"
        description = "Generates the $template template with sculkInit and builds it with its own wrapper."
        dependsOn(prepareGeneratorRepo)
        arguments = spec.first
        expectedJars = spec.second
        sculkVersion = project.version.toString()
        directory = work.map { it.dir("generated/$template") }
        mavenLocal = generatorRepo
        wrapper = rootProject.layout.projectDirectory.file(if (isWindows) "gradlew.bat" else "gradlew")
        javaHome = java21
        javaInstallations = java21.zip(java25) { a, b -> "$a,$b" }
        windows = isWindows
    }
}
// One generated build at a time: each is a whole Gradle build with its own Kotlin daemon.
generatedChecks.zipWithNext { earlier, later -> later.configure { mustRunAfter(earlier) } }

tasks.register("verifyGeneratedProjects") {
    group = "sculk integration"
    description = "Generates every sculkInit template and builds each against freshly published Sculk artifacts."
    dependsOn(generatedChecks)
}
