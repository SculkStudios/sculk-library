import studio.sculk.gradle.PublishedModules
import studio.sculk.gradle.whenAllProjectsEvaluated

plugins {
    `java-platform`
    id("sculk.publish-base")
}

description = "Sculk Studio for Paper in one dependency: every module that runs on a Paper or Folia server with nothing else installed. Contains no code."

javaPlatform {
    allowDependencies()
}

// Members are chosen by PublishedModules.paperSide: no Velocity, Canvas, test kit, plugin integration,
// packet backend or driver binding, so nothing that compiles against a GPL plugin is reachable from here.
whenAllProjectsEvaluated {
    dependencies {
        PublishedModules.paperSide(rootProject).forEach { api(project(it.path)) }
    }
}

// Gradle module metadata would mark this a platform, which Gradle consumers could then only use through
// platform(). Without it, Gradle and Maven both read the POM: a plain aggregate with compile dependencies.
tasks.withType<GenerateModuleMetadata>().configureEach {
    enabled = false
}
