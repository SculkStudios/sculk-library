import studio.sculk.gradle.VerifyBytecodeLevel

// Two Velocity plugins that carry neither Kotlin nor Sculk: both load them from the sculk-velocity-runtime plugin.
// Run by :integration-tests:velocity:verifyVelocity on its own proxy. Never published.

plugins {
    id("sculk.jvm")
    kotlin("plugin.serialization")
}

val harnessSources = project(":integration-tests:harness").layout.projectDirectory.dir("src/main/kotlin")
val requirement = layout.buildDirectory.dir("generated/runtime-requirement")
val pluginVersion = project.version.toString()

// What a plugin built with Packaging.VELOCITY_RUNTIME carries: the Sculk version it needs.
val writeRequirement = tasks.register("writeRuntimeRequirement") {
    val requirement = requirement
    val pluginVersion = pluginVersion
    inputs.property("version", pluginVersion)
    outputs.dir(requirement)
    doLast {
        val file = requirement.get().file("META-INF/sculk/velocity-runtime.properties").asFile
        file.parentFile.mkdirs()
        file.writeText("sculk=$pluginVersion\n")
    }
}

val pluginSets = listOf("first", "second").map { name ->
    sourceSets.create(name) {
        // Each plugin compiles the harness in; the classes are its own, so the two copies never meet.
        kotlin.srcDir(harnessSources)
        resources.srcDir(writeRequirement)
    }
}
val (first, second) = pluginSets

dependencies {
    pluginSets.forEach { set ->
        set.compileOnlyConfigurationName(libs.velocity.api)
        set.compileOnlyConfigurationName(project(":sculk-velocity-runtime"))
    }
    second.compileOnlyConfigurationName(first.output)
}

kotlin {
    compilerOptions {
        optIn.add("studio.sculk.annotation.SculkExperimental")
    }
}

pluginSets.forEach { set ->
    // Velocity 4 publishes its API for Java 25 and runs only on Java 25.
    configurations.named(set.compileClasspathConfigurationName) {
        attributes { attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 25) }
    }
    tasks.named<ProcessResources>(set.processResourcesTaskName) {
        val pluginVersion = pluginVersion
        inputs.property("version", pluginVersion)
        filesMatching("velocity-plugin.json") { expand("version" to pluginVersion) }
    }
    tasks.register<Jar>("${set.name}Jar") {
        archiveBaseName = "sculk-runtime-${set.name}"
        from(set.output)
    }
}

tasks.named<VerifyBytecodeLevel>("verifyBytecodeLevel") {
    archives.from(tasks.named("firstJar"), tasks.named("secondJar"))
}
