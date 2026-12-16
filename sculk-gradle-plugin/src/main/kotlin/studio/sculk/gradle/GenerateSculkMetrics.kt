package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import studio.sculk.annotation.SculkStable
import studio.sculk.tooling.PluginFlavour
import studio.sculk.tooling.metrics.BStats

/**
 * Writes the Java source of the class that starts bStats with the plugin's service id, when
 * `sculk { metrics { bstats(id) } }` names one; writes nothing otherwise. The class compiles against the bStats
 * client the plugin adds to `implementation`, which Shadow relocates into the plugin's package. Beside it goes bStats'
 * licence, at [BStats.LICENCE_PATH], which the shaded jar must carry since the client's own jar holds none.
 */
@SculkStable
@CacheableTask
public abstract class GenerateSculkMetrics : DefaultTask() {
    @get:Input public abstract val flavour: Property<PluginFlavour>

    /** The bStats service id; nothing is generated without one. */
    @get:Input @get:Optional
    public abstract val serviceId: Property<Int>

    /** The fully qualified name of the generated class. */
    @get:Input @get:Optional
    public abstract val metricsClass: Property<String>

    /** The bStats client version, checked here so a typo fails before dependency resolution does. */
    @get:Input public abstract val bstatsVersion: Property<String>

    @get:OutputDirectory public abstract val outputDirectory: DirectoryProperty

    /** Replaces the output directory with the generated metrics sources and bStats' licence. */
    @TaskAction
    public fun generate() {
        val directory = outputDirectory.get().asFile
        directory.deleteRecursively()
        directory.mkdirs()
        val id = serviceId.orNull ?: return
        val className = metricsClass.orNull ?: throw GradleException(MISSING_CLASS)
        val problems = BStats.problems(id, className, bstatsVersion.get())
        if (problems.isNotEmpty()) throw GradleException("sculk { metrics { } }:\n" + problems.joinToString("\n") { "  - $it" })
        val file = directory.resolve(className.replace('.', '/') + ".java")
        file.parentFile.mkdirs()
        file.writeText(BStats.source(flavour.get(), className, id))
        directory.resolve(BStats.LICENCE_PATH).apply { parentFile.mkdirs() }.writeText(BStats.licence())
    }

    private companion object {
        const val MISSING_CLASS = "Set sculk { mainClass } or sculk { metrics { metricsClass } }: the bStats class is generated beside it."
    }
}
