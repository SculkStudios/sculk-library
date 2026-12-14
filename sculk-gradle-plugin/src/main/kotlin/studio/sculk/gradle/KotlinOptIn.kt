package studio.sculk.gradle

import org.gradle.api.Project
import org.jetbrains.kotlin.gradle.tasks.KotlinCompilationTask

/**
 * `sculk { optInExperimental() }`. The only place the plugin names a Kotlin Gradle plugin type: it is compiled
 * against that plugin's API but never depends on it, so this object loads only once the build has applied Kotlin.
 */
internal object KotlinOptIn {
    const val EXPERIMENTAL: String = "studio.sculk.annotation.SculkExperimental"

    fun add(project: Project) {
        project.tasks.withType(KotlinCompilationTask::class.java).configureEach { task ->
            task.compilerOptions.optIn.add(EXPERIMENTAL)
        }
    }
}
