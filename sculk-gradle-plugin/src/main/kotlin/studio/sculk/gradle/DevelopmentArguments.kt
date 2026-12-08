package studio.sculk.gradle

import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.process.CommandLineArgumentProvider

/**
 * The JVM arguments a development run adds: Sculk's development checks, and enhanced class redefinition when the
 * run is on the JetBrains Runtime for hot swap. Read when the task runs, so the `sculk { dev { } }` values are final.
 */
internal class DevelopmentArguments(@get:Input val developmentChecks: Provider<Boolean>, @get:Input val hotswap: Provider<Boolean>) :
    CommandLineArgumentProvider {
    override fun asArguments(): Iterable<String> = buildList {
        if (developmentChecks.get()) add("-D$DEVELOPMENT_PROPERTY=true")
        // Only the JetBrains Runtime knows this flag; any other JVM refuses to start with it.
        if (hotswap.get()) add("-XX:+AllowEnhancedClassRedefinition")
    }

    private companion object {
        // SculkRuntime.DEVELOPMENT_PROPERTY in sculk-platform-api, which the build plugin does not depend on.
        const val DEVELOPMENT_PROPERTY = "sculk.development"
    }
}
