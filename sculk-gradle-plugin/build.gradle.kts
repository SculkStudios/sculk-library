import com.vanniktech.maven.publish.GradlePublishPlugin
import org.gradle.api.attributes.plugin.GradlePluginApiVersion
import org.gradle.plugin.compatibility.compatibility
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import studio.sculk.gradle.PublishedModules
import studio.sculk.gradle.serverMatrix
import studio.sculk.gradle.whenAllProjectsEvaluated

plugins {
    id("sculk.library")
    id("sculk.publish-base")
    id("com.gradle.plugin-publish")
}

description = "Sculk Studio Gradle plugin: plugin metadata, library loading or shading, run tasks and the Doctor."

kotlin {
    compilerOptions {
        // Gradle loads the plugin with its embedded Kotlin standard library (2.4.0 on 9.7) and reads its
        // metadata at language level 2.2, which accepts 2.3 and nothing newer; class-compiled lambdas keep
        // providers serialisable for the configuration cache.
        languageVersion = KotlinVersion.KOTLIN_2_3
        apiVersion = KotlinVersion.KOTLIN_2_3
        freeCompilerArgs.addAll("-Xlambdas=class", "-Xsam-conversions=class")
        // The Doctor's finding model in sculk-core is experimental and shared with the runtime Doctor (ADR-0052).
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

dependencies {
    implementation(project(":sculk-tooling-core"))
    implementation(libs.gradle.shadow)
    implementation(libs.gradle.run.task)
    compileOnly(project(":sculk-core"))
    // Only for sculk { optInExperimental() }, which names Kotlin's compile task type once the build has applied Kotlin.
    compileOnly(libs.gradle.kotlin.api)
    testImplementation(project(":sculk-core"))
    // run-task and Shadow call Kotlin DSL extensions, which a real build supplies and ProjectBuilder does not.
    testRuntimeOnly(gradleKotlinDsl())
}

gradlePlugin {
    website = "https://docs.sculk.studio/start/gradle-plugin/"
    vcsUrl = "https://github.com/SculkStudios/sculk-library"
    plugins {
        register("sculk") {
            id = "studio.sculk"
            implementationClass = "studio.sculk.gradle.SculkPlugin"
            displayName = "Sculk Studio"
            description =
                "Builds Paper, Folia and Velocity plugins on Sculk Studio: metadata, library loading or shading, run tasks and checks."
            tags = listOf("minecraft", "paper", "folia", "velocity", "plugin")
            compatibility {
                features {
                    configurationCache = true
                    // Proved by the Isolated Projects build in SculkPluginFunctionalTest; the plugin reads only its own project.
                    isolatedProjects = true
                }
            }
        }
        // A settings plugin, so it runs in an empty directory (ADR-0060).
        register("sculkInit") {
            id = "studio.sculk.init"
            implementationClass = "studio.sculk.gradle.SculkInitPlugin"
            displayName = "Sculk Studio project generator"
            description = "Creates a new Paper, Folia or Velocity plugin project on Sculk Studio with sculkInit."
            tags = listOf("minecraft", "paper", "folia", "velocity", "plugin", "template")
        }
    }
}

mavenPublishing {
    configure(GradlePublishPlugin())
}

// The plugin must load on the oldest Gradle it supports, not only on the one that builds it.
val minimumGradle = "9.7.0"
configurations.named { it == "apiElements" || it == "runtimeElements" }.configureEach {
    attributes {
        attribute(GradlePluginApiVersion.GRADLE_PLUGIN_API_VERSION_ATTRIBUTE, objects.named<GradlePluginApiVersion>(minimumGradle))
    }
}

// The plugin's defaults: its own Sculk version and the server builds gradle/servers.json pins.
val generateDefaults = tasks.register("generateDefaults") {
    description = "Writes the Sculk version and the pinned server builds into the plugin."
    val matrix = serverMatrix()
    val values = mapOf(
        "sculk.version" to project.version.toString(),
        "paper.version" to matrix.paperCurrent.version,
        "paper.build" to matrix.paperCurrent.build.toString(),
        "folia.version" to matrix.folia.version,
        "folia.build" to matrix.folia.build.toString(),
        "velocity.version" to matrix.velocity.version,
        "velocity.build" to matrix.velocity.build.toString(),
    )
    val output = layout.buildDirectory.dir("generated/sculk-defaults")
    inputs.property("values", values)
    outputs.dir(output)
    doLast {
        val file = output.get().file("studio/sculk/gradle/defaults.properties").asFile
        file.parentFile.mkdirs()
        file.writeText(values.entries.joinToString("\n", postfix = "\n") { (key, value) -> "$key=$value" })
    }
}
sourceSets.main {
    resources.srcDir(generateDefaults)
}

// Functional tests build small plugins with Gradle TestKit against this checkout's artifacts, published
// into the consumer test repository, on the oldest supported Gradle and on the wrapper's.
val functionalTest: SourceSet = sourceSets.create("functionalTest")
configurations[functionalTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[functionalTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())
dependencies {
    "functionalTestImplementation"(gradleTestKit())
}

val fixtureModules = listOf(
    "sculk-bom", "sculk-tooling-core", "sculk-paper", "sculk-config", "sculk-luckperms",
    "sculk-votifier-paper", "sculk-prompts-floodgate", "sculk-velocity", "sculk-velocity-runtime",
    "sculk-commands-paper", "sculk-codegen-annotations", "sculk-codegen-ksp",
)
val functionalTestTask = tasks.register<Test>("functionalTest") {
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    description = "Builds Bukkit, Paper and Velocity plugins with this plugin on Gradle $minimumGradle and ${gradle.gradleVersion}."
    testClassesDirs = functionalTest.output.classesDirs
    classpath = functionalTest.runtimeClasspath
    // velocity-api 4 is Java 25 bytecode; the fixtures compile against it.
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(25) }
    dependsOn("publishAllPublicationsToConsumerTestRepository")
    val repository = rootProject.layout.buildDirectory.dir("consumer-repo")
    inputs.dir(repository).withPropertyName("repository").optional()
    systemProperty("sculk.version", project.version.toString())
    systemProperty("sculk.gradleVersions", "$minimumGradle,${gradle.gradleVersion}")
    systemProperty("sculk.paperApi", libs.versions.paper.floor.get())
    systemProperty("sculk.velocityApi", libs.versions.velocity.get())
    systemProperty("sculk.kotlinVersion", libs.versions.kotlin.get())
    systemProperty("sculk.kspVersion", libs.versions.ksp.get())
    systemProperty("sculk.serializationVersion", libs.versions.serialization.get())
    // An anchor above the floor whose API is still Java 21 bytecode, for the compatibility fixture.
    systemProperty("sculk.paperApiNewer", serverMatrix().paper.first { it.version == "1.21.11" }.apiVersion)
    systemProperty("sculk.testKitDir", gradle.gradleUserHomeDir.resolve("sculk-testkit").absolutePath)
    systemProperty("sculk.repository", repository.get().asFile.toURI().toString())
    systemProperty("sculk.licence", isolated.rootProject.projectDirectory.file("LICENSE").asFile.absolutePath)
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
    // The runtime declares its modules in a projectsEvaluated callback of its own, which may not have run yet.
    PublishedModules.velocitySide(rootProject).forEach(::visit)
    functionalTestTask.configure {
        closure.forEach { dependsOn(it.tasks.named("publishAllPublicationsToConsumerTestRepository")) }
    }
}
