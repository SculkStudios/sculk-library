package studio.sculk.gradle

import org.gradle.api.Project
import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.testing.Test
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register
import org.gradle.language.base.plugins.LifecycleBasePlugin
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

/** The Java versions every verification suite runs on: the floor and the build JDK, as `test` and `testJdk25` do. */
internal val VERIFICATION_JDKS: List<Int> = listOf(21, 25)

/**
 * A test source set outside `test`, which sees the module's internals and its test dependencies, so a suite
 * that is too slow for every build still reads like a unit test. `check` compiles it, so it cannot rot.
 */
internal fun Project.verificationSourceSet(name: String, dependency: String): SourceSet {
    val sourceSets = extensions.getByType<SourceSetContainer>()
    val test = sourceSets.getByName("test")
    val set = sourceSets.create(name)
    configurations.getByName(set.implementationConfigurationName).extendsFrom(configurations.getByName(test.implementationConfigurationName))
    configurations.getByName(set.runtimeOnlyConfigurationName).extendsFrom(configurations.getByName(test.runtimeOnlyConfigurationName))
    val kotlin = extensions.getByType<KotlinJvmProjectExtension>()
    kotlin.target.compilations.getByName(name).associateWith(kotlin.target.compilations.getByName("main"))
    val library: Provider<out ExternalModuleDependency> =
        extensions.getByType<VersionCatalogsExtension>().named("libs").findLibrary(dependency).get()
    dependencies.add(set.implementationConfigurationName, library)
    tasks.named(LifecycleBasePlugin.CHECK_TASK_NAME) { dependsOn(set.classesTaskName) }
    return set
}

/** One [Test] task per Java version in [VERIFICATION_JDKS] over [set]: `<name>` on 21, `<name>Jdk25` on 25. */
internal fun Project.verificationTests(set: SourceSet, name: String, describe: String, configure: Test.() -> Unit): List<TaskProvider<Test>> {
    val toolchains = extensions.getByType<JavaToolchainService>()
    return VERIFICATION_JDKS.map { jdk ->
        tasks.register<Test>(if (jdk == VERIFICATION_JDKS.first()) name else "${name}Jdk$jdk") {
            description = "$describe on Java $jdk."
            group = LifecycleBasePlugin.VERIFICATION_GROUP
            testClassesDirs = set.output.classesDirs
            classpath = set.runtimeClasspath
            javaLauncher.set(toolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(jdk)) })
            shouldRunAfter("test")
            configure()
        }
    }
}
