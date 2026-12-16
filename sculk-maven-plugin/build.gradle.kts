import studio.sculk.gradle.MavenDistributions
import studio.sculk.gradle.mavenDistribution
import studio.sculk.gradle.whenAllProjectsEvaluated

plugins {
    id("sculk.library")
    id("sculk.publish-kotlin")
}

description = "Sculk Studio Maven plugin: plugin metadata, the Paper library loader and the Doctor, over sculk-tooling-core."

dependencies {
    implementation(project(":sculk-tooling-core"))
    // The stability markers have binary retention; nothing loads them at run time.
    compileOnly(project(":sculk-core"))
    // Maven provides its API to every plugin at run time. Only the classes the Mojos name are compiled
    // against, so Maven's own dependency graph stays out of this build.
    listOf(libs.maven.plugin.api, libs.maven.core, libs.maven.model, libs.maven.artifact).forEach {
        compileOnly(it) { isTransitive = false }
        testImplementation(it) { isTransitive = false }
    }
    compileOnly(libs.maven.plugin.annotations)
    annotationProcessor(project(":tooling:maven-descriptor"))
    testImplementation(project(":sculk-core"))
}

// META-INF/maven/plugin.xml comes from the Mojo annotations and Javadoc (ADR-0050); what the annotations
// cannot say about the plugin itself is passed here.
tasks.compileJava {
    val pluginOptions = mapOf(
        "name" to "Sculk Studio Maven plugin",
        "description" to project.description.orEmpty(),
        "groupId" to project.group.toString(),
        "artifactId" to project.name,
        "version" to project.version.toString(),
        "goalPrefix" to "sculk",
        "requiredJavaVersion" to "21",
        "requiredMavenVersion" to "3.9.0",
    )
    inputs.property("pluginOptions", pluginOptions)
    options.compilerArgs.addAll(pluginOptions.map { (key, value) -> "-Asculk.maven.$key=$value" })
}

mavenPublishing {
    pom {
        packaging = "maven-plugin"
    }
}

// Dokka orders a Java class's inheritors, and the page it links a member inherited from Maven's AbstractMojo to, by how
// the file system lists the sources, so the javadoc jar differed between runner images. The pages leave out inherited
// members and the internal base class, the only class with more than one inheritor.
dokka {
    dokkaPublications.configureEach { suppressInheritedMembers = true }
    dokkaSourceSets.configureEach {
        suppressedFiles.from("src/main/java/studio/sculk/maven/AbstractSculkMojo.java")
    }
}

// Functional tests run real Maven builds of small plugins against this checkout's artifacts, published into
// the consumer test repository, on every pinned Maven release.
val functionalTest: SourceSet = sourceSets.create("functionalTest")
configurations[functionalTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[functionalTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())

val mavens = MavenDistributions.PINNED.keys.map { mavenDistribution(it) }
val fixtureModules = listOf(
    "sculk-bom",
    "sculk-tooling-core",
    "sculk-maven-plugin",
    "sculk-paper",
    "sculk-config",
    "sculk-luckperms",
    "sculk-votifier-paper",
    "sculk-velocity",
)
val functionalTestTask = tasks.register<Test>("functionalTest") {
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    description = "Builds Bukkit, Paper and Velocity plugins with this plugin on Maven ${MavenDistributions.PINNED.keys.joinToString()}."
    testClassesDirs = functionalTest.output.classesDirs
    classpath = functionalTest.runtimeClasspath
    // velocity-api 4 is Java 25 bytecode; the fixtures compile against it, and Maven runs on this JDK.
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(25) }
    dependsOn("publishAllPublicationsToConsumerTestRepository")
    mavens.forEach { dependsOn(it.unpack) }
    val repository = rootProject.layout.buildDirectory.dir("consumer-repo")
    inputs.dir(repository).withPropertyName("repository").optional()
    systemProperty("sculk.version", project.version.toString())
    systemProperty("sculk.mavens", mavens.joinToString(",") { it.launcher.get() })
    systemProperty("sculk.paperApi", libs.versions.paper.floor.get())
    systemProperty("sculk.velocityApi", libs.versions.velocity.get())
    systemProperty("sculk.repository", repository.get().asFile.toURI().toString())
    systemProperty("sculk.licence", isolated.rootProject.projectDirectory.file("LICENSE").asFile.absolutePath)
    // Outside build/, so Maven's own plugins and libraries survive a clean and CI restores them with the Gradle home;
    // one per checkout, since the test deletes studio/sculk from it first. Every run still resolves Sculk afresh.
    val checkout = rootDir.absolutePath.hashCode().toUInt().toString(16)
    systemProperty("sculk.localRepository", gradle.gradleUserHomeDir.resolve("sculk-functional-m2/$checkout").absolutePath)
    val pluginJar = tasks.jar.flatMap { it.archiveFile }
    inputs.file(pluginJar).withPropertyName("pluginJar")
    systemProperty("sculk.pluginJar", pluginJar.get().asFile.absolutePath)
    systemProperty("sculk.sources", layout.projectDirectory.dir("src/main/java").asFile.absolutePath)
    systemProperty("sculk.mavenApi", libs.versions.maven.api.get())
    systemProperty("sculk.mavenPluginTools", libs.versions.maven.plugin.tools.get())
    maxHeapSize = "1g"
    outputs.upToDateWhen { false }
}

// Each fixture's Sculk modules, with every Sculk module they depend on, publish first.
whenAllProjectsEvaluated {
    val closure = mutableSetOf<Project>()
    fun visit(module: Project) {
        if (!closure.add(module)) return
        listOf("api", "implementation", "runtimeOnly").mapNotNull { module.configurations.findByName(it) }
            .flatMap { it.dependencies.withType<ProjectDependency>() }
            .forEach { visit(rootProject.project(it.path)) }
    }
    fixtureModules.forEach { visit(rootProject.project(":$it")) }
    functionalTestTask.configure {
        closure.forEach { dependsOn(it.tasks.named("publishAllPublicationsToConsumerTestRepository")) }
    }
}
