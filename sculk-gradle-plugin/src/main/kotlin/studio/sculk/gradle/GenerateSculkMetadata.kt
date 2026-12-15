package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.tooling.BuildTool
import studio.sculk.tooling.LibraryLoading
import studio.sculk.tooling.PluginDependency
import studio.sculk.tooling.PluginFlavour
import studio.sculk.tooling.PluginLayout
import studio.sculk.tooling.PluginMetadata
import studio.sculk.tooling.PluginMetadataFiles
import studio.sculk.tooling.SculkModules

/**
 * Writes `plugin.yml`, `paper-plugin.yml` or `velocity-plugin.json` from the `sculk { }` block, with the
 * libraries the server loads. Fails with every problem at once when the block cannot describe a valid plugin.
 */
@SculkStable
@CacheableTask
public abstract class GenerateSculkMetadata : DefaultTask() {
    @get:Input public abstract val flavour: Property<PluginFlavour>

    @get:Input public abstract val pluginName: Property<String>

    @get:Input public abstract val pluginId: Property<String>

    @get:Input public abstract val pluginVersion: Property<String>

    @get:Input @get:Optional
    public abstract val mainClass: Property<String>

    @get:Input @get:Optional
    public abstract val apiVersion: Property<String>

    @get:Input @get:Optional
    public abstract val pluginDescription: Property<String>

    @get:Input public abstract val authors: ListProperty<String>

    @get:Input @get:Optional
    public abstract val website: Property<String>

    @get:Input public abstract val foliaSupported: Property<Boolean>

    @get:Input @get:Optional
    public abstract val bootstrapper: Property<String>

    /** The generated Paper loader; named in the metadata only when there are libraries to load. */
    @get:Input @get:Optional
    public abstract val loaderClass: Property<String>

    @get:Input public abstract val dependencies: ListProperty<PluginDependency>

    /** The Sculk modules the `sculk { }` block asks for, checked against the flavour. */
    @get:Input public abstract val modules: SetProperty<String>

    /** Maven Resolver coordinates of every library the server loads. */
    @get:Input public abstract val libraries: ListProperty<String>

    /** The `sculkLibrary` dependencies that are not Maven artifacts, such as projects and files, which no loader can fetch. */
    @get:Input public abstract val notModules: ListProperty<String>

    /** Repositories, id to URL, the author added for the library loader. */
    @get:Input public abstract val libraryRepositories: MapProperty<String, String>

    /**
     * Under packaging `VELOCITY_RUNTIME`, the Sculk version the plugin is built against: the metadata depends on the
     * `sculk` plugin, and the jar names the version so the proxy's sculk plugin can report when it is too old.
     */
    @SculkExperimental
    @get:Input
    @get:Optional
    public abstract val velocityRuntimeVersion: Property<String>

    @get:OutputDirectory public abstract val outputDirectory: DirectoryProperty

    /** Replaces the output directory with the plugin descriptor; fails the build when the main class is not set. */
    @TaskAction
    public fun generate() {
        val flavour = flavour.get()
        val main = mainClass.orNull ?: throw GradleException("Set sculk { mainClass = \"com.example.MyPlugin\" }: the plugin's main class.")
        val libraries = if (flavour == PluginFlavour.BUKKIT) libraries.get() else emptyList()
        val loader = loaderClass.orNull.takeIf { flavour == PluginFlavour.PAPER && this.libraries.get().isNotEmpty() }
        val metadata = PluginMetadata(
            flavour = flavour,
            name = pluginName.get(),
            version = pluginVersion.get(),
            main = main,
            id = pluginId.get().takeIf { flavour == PluginFlavour.VELOCITY },
            apiVersion = apiVersion.orNull.takeIf { flavour != PluginFlavour.VELOCITY },
            description = pluginDescription.orNull,
            authors = authors.get(),
            website = website.orNull,
            foliaSupported = foliaSupported.get() && flavour != PluginFlavour.VELOCITY,
            bootstrapper = bootstrapper.orNull,
            loader = loader,
            dependencies = dependencies.get() + runtimeDependency(flavour, dependencies.get()),
            libraries = libraries,
        )
        val loading = LibraryLoading.check(
            flavour,
            this.libraries.get(),
            notModules.get(),
            libraryRepositories.get().isNotEmpty(),
            BuildTool.GRADLE,
        )
        loading.warnings.forEach(logger::warn)
        val problems = SculkModules.bundled().problems(flavour, modules.get()) + PluginMetadataFiles.problems(metadata) +
            (if (flavour == PluginFlavour.VELOCITY && this.libraries.get().isNotEmpty()) listOf(VELOCITY_LIBRARIES) else emptyList()) +
            loading.errors
        if (problems.isNotEmpty()) {
            throw GradleException(
                "The sculk { } block cannot describe this plugin:\n" + problems.distinct().joinToString("\n") {
                    "  - $it"
                },
            )
        }
        val directory = outputDirectory.get().asFile
        directory.deleteRecursively()
        directory.mkdirs()
        directory.resolve(flavour.metadataFile).writeText(PluginMetadataFiles.write(metadata))
        velocityRuntimeVersion.orNull?.takeIf { flavour == PluginFlavour.VELOCITY }?.let { version ->
            directory.resolve(PluginLayout.VELOCITY_RUNTIME_REQUIREMENT).apply { parentFile.mkdirs() }.writeText("sculk=$version\n")
        }
    }

    private fun runtimeDependency(flavour: PluginFlavour, declared: List<PluginDependency>): List<PluginDependency> {
        if (flavour != PluginFlavour.VELOCITY || !velocityRuntimeVersion.isPresent) return emptyList()
        val runtime = declared.firstOrNull { it.name == PluginLayout.VELOCITY_RUNTIME_ID }
            ?: return listOf(PluginDependency(PluginLayout.VELOCITY_RUNTIME_ID))
        if (!runtime.required) {
            throw GradleException("VELOCITY_RUNTIME requires the sculk plugin. Remove its optional declaration or set required = true.")
        }
        return emptyList()
    }

    private companion object {
        const val VELOCITY_LIBRARIES = "Velocity has no library loader; move the sculkLibrary dependencies to implementation."
    }
}
