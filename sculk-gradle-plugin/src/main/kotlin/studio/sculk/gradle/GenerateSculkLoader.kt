package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import studio.sculk.annotation.SculkStable
import studio.sculk.tooling.PaperLoaderSource
import studio.sculk.tooling.PluginFlavour

/**
 * Writes the Java source of a Paper plugin's `PluginLoader` that loads its libraries through Paper's
 * `MavenLibraryResolver`. Writes nothing for other flavours or when there is nothing to load.
 */
@SculkStable
@CacheableTask
public abstract class GenerateSculkLoader : DefaultTask() {
    @get:Input public abstract val flavour: Property<PluginFlavour>

    @get:Input @get:Optional
    public abstract val loaderClass: Property<String>

    /** Maven Resolver coordinates of every library the server loads. */
    @get:Input public abstract val libraries: ListProperty<String>

    /** Repositories, id to URL, tried after the Central mirror. */
    @get:Input public abstract val repositories: MapProperty<String, String>

    @get:OutputDirectory public abstract val outputDirectory: DirectoryProperty

    /** Replaces the output directory with the generated loader sources. */
    @TaskAction
    public fun generate() {
        val directory = outputDirectory.get().asFile
        directory.deleteRecursively()
        directory.mkdirs()
        val className = loaderClass.orNull ?: return
        if (flavour.get() != PluginFlavour.PAPER || libraries.get().isEmpty()) return
        val file = directory.resolve(className.replace('.', '/') + ".java")
        file.parentFile.mkdirs()
        file.writeText(PaperLoaderSource.write(className, libraries.get(), repositories.get()))
    }
}
