import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import com.github.jengelman.gradle.plugins.shadow.transformers.KotlinModuleMetadataTransformer
import studio.sculk.gradle.BundledLicences
import studio.sculk.gradle.PublishedModules
import studio.sculk.gradle.VerifyBytecodeLevel
import studio.sculk.gradle.whenAllProjectsEvaluated

plugins {
    id("sculk.library")
    id("sculk.publish")
    id("com.gradleup.shadow")
}

description = "Sculk Studio runtime plugin for Velocity: Kotlin, kotlinx and every Sculk module that runs on a bare " +
    "proxy, loaded once and shared by the plugins that depend on it."

dependencies {
    compileOnly(libs.velocity.api)
}

// The bundle is derived from the build like the BOM (PublishedModules.velocitySide), once every project is
// evaluated. `api`, so compileOnly on this artifact compiles against exactly what the proxy will carry.
whenAllProjectsEvaluated {
    dependencies {
        PublishedModules.velocitySide(rootProject).forEach { api(project(it.path)) }
    }
}

// The proxy provides SLF4J, and a second copy would never be loaded: plugin class loaders ask the proxy first.
val providedByProxy = setOf("org.slf4j")

// Velocity 4 publishes its API as a Java 25 library and runs only on Java 25, so compiling against
// it is safe; this module's own bytecode stays at 21 like every other.
configurations.compileClasspath {
    attributes { attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25) }
}

tasks.processResources {
    val pluginVersion = project.version.toString()
    inputs.property("version", pluginVersion)
    filesMatching("velocity-plugin.json") { expand("version" to pluginVersion) }
}

// The proxy loads the plugin jar, which operators download as the `plugin` classifier; the main jar and its POM
// stay an ordinary library so `compileOnly` on this artifact compiles against exactly what the proxy will carry.
shadow {
    addShadowVariantIntoJavaComponent = false
    addShadowJarToAssembleLifecycle = true
}

val writeBundledLicences = tasks.register<BundledLicences>("writeBundledLicences") {
    description = "Lists every component the plugin jar bundles with its licence, and copies the licence texts."
    components.set(
        configurations.runtimeClasspath.flatMap { classpath ->
            classpath.incoming.resolutionResult.rootComponent.map(BundledLicences::componentsOf)
        },
    )
    module.set(project.name)
    excludedGroups.set(providedByProxy)
    licenceTexts.from(layout.projectDirectory.dir("licences"))
    sculkLicence.set(rootProject.layout.projectDirectory.file("LICENSE"))
    outputDirectory.set(layout.buildDirectory.dir("generated/bundled-licences"))
}

tasks.named<ShadowJar>("shadowJar") {
    archiveClassifier = "plugin"
    configurations = listOf(project.configurations.runtimeClasspath.get())
    dependencies { providedByProxy.forEach { exclude(dependency("$it:.*:.*")) } }
    // Nothing is relocated: sharing one unrelocated copy of Kotlin and Sculk is the point of this plugin.
    exclude("module-info.class", "META-INF/versions/*/module-info.class", "META-INF/maven/**", "META-INF/LICENSE*", "META-INF/NOTICE*")
    // Android shrinker rules and the coroutines debug agent's class image, which no proxy reads.
    exclude("DebugProbesKt.bin", "META-INF/proguard/**", "META-INF/com.android.tools/**")
    filesMatching(listOf("META-INF/services/**", "META-INF/*.kotlin_module")) { duplicatesStrategy = DuplicatesStrategy.INCLUDE }
    mergeServiceFiles()
    transform(KotlinModuleMetadataTransformer::class.java)
    from(writeBundledLicences)
}

publishing.publications.withType<MavenPublication>().matching { it.name == "maven" }.configureEach {
    artifact(tasks.named("shadowJar")) { classifier = "plugin" }
}

tasks.named<VerifyBytecodeLevel>("verifyBytecodeLevel") {
    archives.from(tasks.named("shadowJar"))
}
