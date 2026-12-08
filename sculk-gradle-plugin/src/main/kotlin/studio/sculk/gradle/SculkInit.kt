package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.initialization.Settings
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import org.gradle.api.tasks.options.Option
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.tooling.init.PaperMetadata
import studio.sculk.tooling.init.ProjectGenerator
import studio.sculk.tooling.init.ProjectOptions
import studio.sculk.tooling.init.ProjectPlatform

/**
 * `studio.sculk.init`, a settings plugin: applied in the `settings.gradle.kts` of an empty directory, it adds
 * `sculkInit`, which writes a new Sculk plugin project there and then the Gradle wrapper (ADR-0060).
 */
@SculkExperimental
public abstract class SculkInitPlugin : Plugin<Settings> {
    override fun apply(settings: Settings) {
        settings.gradle.rootProject { project ->
            project.tasks.register("sculkInit", SculkInit::class.java) {
                it.group = "sculk"
                it.description = "Creates a Sculk plugin project in this directory: --name, --group, --platform, --metadata, --modules."
                it.projectDirectory.set(project.layout.projectDirectory)
                it.sculkRepository.set(project.providers.gradleProperty("sculk.repository"))
                it.finalizedBy("wrapper")
            }
        }
    }
}

/**
 * Writes the project [ProjectGenerator] renders from the options into [projectDirectory], replacing only the
 * settings file that applied `studio.sculk.init`. Refuses a directory that already holds a build or sources.
 */
@SculkExperimental
@UntrackedTask(because = "It creates a new project once, in the directory it runs in.")
public abstract class SculkInit : DefaultTask() {
    /** The plugin's name, which also names its main class. */
    @get:Input
    @get:Option(option = "name", description = "The plugin's name, such as MyPlugin.")
    public abstract val pluginName: Property<String>

    /** The Maven group, such as `com.example`. */
    @get:Input
    @get:Option(option = "group", description = "The Maven group, such as com.example.")
    public abstract val projectGroup: Property<String>

    /** The Kotlin package. Defaults to the group and the lower-cased name. */
    @get:Input
    @get:Optional
    @get:Option(option = "package", description = "The Kotlin package. Defaults to the group and the lower-cased name.")
    public abstract val packageName: Property<String>

    /** `paper`, `folia`, `velocity` or `network`. Defaults to `paper`. */
    @get:Input
    @get:Option(option = "platform", description = "paper, folia, velocity, or network for a Paper and a Velocity plugin.")
    public abstract val platform: Property<String>

    /** `paper-plugin` or `plugin-yml`. Defaults to `paper-plugin`. */
    @get:Input
    @get:Option(option = "metadata", description = "paper-plugin (paper-plugin.yml) or plugin-yml (plugin.yml).")
    public abstract val metadata: Property<String>

    /** Comma-separated Sculk modules beyond the platform's own, such as `config,inventory`. */
    @get:Input
    @get:Option(option = "modules", description = "Comma-separated Sculk modules to add, such as config,inventory.")
    public abstract val modules: Property<String>

    /** Leaves out the test kit, JUnit and the example test. */
    @get:Input
    @get:Option(option = "no-tests", description = "Leaves out the test setup.")
    public abstract val noTests: Property<Boolean>

    /** Leaves out the GitHub Actions workflow. */
    @get:Input
    @get:Option(option = "no-ci", description = "Leaves out the GitHub Actions workflow.")
    public abstract val noCi: Property<Boolean>

    /** A repository the generated settings read Sculk from before Maven Central: the Gradle property `sculk.repository`. */
    @get:Optional
    @get:Input
    public abstract val sculkRepository: Property<String>

    /** Where the project is written. */
    @get:Internal
    public abstract val projectDirectory: DirectoryProperty

    init {
        platform.convention(ProjectPlatform.PAPER.id)
        metadata.convention(PaperMetadata.PAPER_PLUGIN.id)
        modules.convention("")
        noTests.convention(false)
        noCi.convention(false)
    }

    /** Renders and writes the project. */
    @TaskAction
    public fun create() {
        val name = pluginName.orNull ?: throw GradleException("Give the plugin a name: --name=MyPlugin")
        val group = projectGroup.orNull ?: throw GradleException("Give the project a group: --group=com.example")
        val platform = ProjectPlatform.of(platform.get())
            ?: throw GradleException("--platform must be one of ${ProjectPlatform.entries.joinToString { it.id }}.")
        val metadata = PaperMetadata.of(metadata.get())
            ?: throw GradleException("--metadata must be one of ${PaperMetadata.entries.joinToString { it.id }}.")
        val defaults = ProjectOptions(name, group, platform, metadata)
        val options = defaults.copy(
            packageName = packageName.orNull ?: defaults.packageName,
            modules = modules.get().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
            tests = !noTests.get(),
            ci = !noCi.get(),
        )
        val project = when (val result = ProjectGenerator.generate(options, sculkRepository = sculkRepository.orNull)) {
            is SculkResult.Success -> result.value
            is SculkFailure -> throw GradleException(result.describe())
        }
        val root = projectDirectory.get().asFile
        val taken = listOf("build.gradle.kts", "build.gradle", "src", "paper", "velocity").filter { root.resolve(it).exists() }
        if (taken.isNotEmpty()) {
            throw GradleException("${root.absolutePath} already holds ${taken.joinToString()}; run sculkInit in an empty directory.")
        }
        // The settings file that applied this plugin is replaced by the generated one; a Groovy one would shadow it.
        root.resolve("settings.gradle").delete()
        project.files.forEach { (path, text) ->
            val file = root.resolve(path)
            file.parentFile.mkdirs()
            file.writeText(text)
        }
        logger.lifecycle("Created ${options.name} (${platform.id}) in ${root.absolutePath}. Next: ./gradlew build")
    }
}
