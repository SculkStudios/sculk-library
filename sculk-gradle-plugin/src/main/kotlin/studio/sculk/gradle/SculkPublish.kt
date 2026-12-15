package studio.sculk.gradle

import org.gradle.api.Action
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.model.ObjectFactory
import org.gradle.api.plugins.ExtensionAware
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import org.gradle.api.tasks.options.Option
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.tooling.PluginFlavour
import studio.sculk.tooling.publish.HangarTarget
import studio.sculk.tooling.publish.ModrinthTarget
import studio.sculk.tooling.publish.Publishing
import studio.sculk.tooling.publish.Release
import studio.sculk.tooling.publish.ReleaseChannel
import javax.inject.Inject

/**
 * `sculk { publish { } }`: uploads the plugin jar to Modrinth and Hangar. Tokens are read only from an
 * environment variable or a Gradle property, and a task refuses to run when its token appears in a build file or
 * a `gradle.properties` inside the build, which are checked in.
 */
@SculkExperimental
public abstract class SculkPublishExtension @Inject constructor(objects: ObjectFactory) {
    /** The version number published. Defaults to the plugin version. */
    public abstract val version: Property<String>

    /** The version's display name. Defaults to the plugin name and [version]. */
    public abstract val versionName: Property<String>

    /** Release, beta or alpha. Defaults to [ReleaseChannel.RELEASE]. */
    public abstract val channel: Property<ReleaseChannel>

    /**
     * The Minecraft versions claimed. Defaults to the versions Sculk is tested on (`COMPATIBILITY.md`) from the
     * plugin's `apiVersion` up.
     */
    public abstract val gameVersions: ListProperty<String>

    /** A Markdown file whose text is the changelog. Empty when unset. */
    public abstract val changelog: RegularFileProperty

    /** The file uploaded. Doctor and the probe always check the default finished jar, even when this file is overridden. */
    public abstract val file: RegularFileProperty

    /** Whether the tasks only write what they would send to `build/reports/sculk/`. Defaults to false. */
    public abstract val dryRun: Property<Boolean>

    /** The Modrinth project. */
    public val modrinth: ModrinthSpec = objects.newInstance(ModrinthSpec::class.java)

    /** The Hangar project. */
    public val hangar: HangarSpec = objects.newInstance(HangarSpec::class.java)

    /** Configures the Modrinth project. */
    public fun modrinth(action: Action<ModrinthSpec>) {
        action.execute(modrinth)
    }

    /** Configures the Hangar project. */
    public fun hangar(action: Action<HangarSpec>) {
        action.execute(hangar)
    }
}

/** Where `publishModrinth` uploads. Nothing is published to Modrinth while [projectId] is unset. */
@SculkExperimental
public abstract class ModrinthSpec {
    /** The project's id or slug. */
    public abstract val projectId: Property<String>

    /** Modrinth loader ids. Defaults to `paper`, with `folia` when the plugin supports it, or `velocity`. */
    public abstract val loaders: ListProperty<String>

    /** Whether the version is featured on the project page. Defaults to false. */
    public abstract val featured: Property<Boolean>

    /** The environment variable holding the token. Defaults to `MODRINTH_TOKEN`; the Gradle property `modrinth.token` is read after it. */
    public abstract val tokenVariable: Property<String>

    /** The API root. Defaults to `https://api.modrinth.com/v2`. */
    public abstract val apiUrl: Property<String>
}

/** Where `publishHangar` uploads. Nothing is published to Hangar while [projectId] is unset. */
@SculkExperimental
public abstract class HangarSpec {
    /** The project's slug or id. */
    public abstract val projectId: Property<String>

    /** The channel. Defaults to `Release`, `Beta` or `Alpha` after the release channel. */
    public abstract val channel: Property<String>

    /** `PAPER` or `VELOCITY`. Defaults after the plugin's flavour. */
    public abstract val platform: Property<String>

    /** The platform versions claimed. Defaults to the game versions on Paper and the tested Velocity's major and minor on Velocity. */
    public abstract val platformVersions: ListProperty<String>

    /** The environment variable holding the API key. Defaults to `HANGAR_TOKEN`; the Gradle property `hangar.token` is read after it. */
    public abstract val tokenVariable: Property<String>

    /** The API root. Defaults to `https://hangar.papermc.io/api/v1`. */
    public abstract val apiUrl: Property<String>
}

/** Uploads to Modrinth or Hangar, or with `--dry-run` only reports what it would send. */
@SculkExperimental
@UntrackedTask(because = "Its result is stored by the service, not in the build.")
public abstract class SculkPublishTask : DefaultTask() {
    /** `Modrinth` or `Hangar`. */
    @get:Input public abstract val service: Property<String>

    /** The project on the service. */
    @get:Input @get:Optional
    public abstract val projectId: Property<String>

    /** The version number. */
    @get:Input public abstract val releaseVersion: Property<String>

    /** The version name. */
    @get:Input public abstract val releaseName: Property<String>

    /** The release channel. */
    @get:Input public abstract val channel: Property<ReleaseChannel>

    /** The game versions. */
    @get:Input public abstract val gameVersions: ListProperty<String>

    /** The changelog file, if any. */
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    public abstract val changelog: RegularFileProperty

    /** The file uploaded. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    public abstract val file: RegularFileProperty

    /** Modrinth loaders, or the Hangar platform as its one element. */
    @get:Input public abstract val loaders: ListProperty<String>

    /** Hangar platform versions. */
    @get:Input public abstract val platformVersions: ListProperty<String>

    /** Hangar channel, or whether the Modrinth version is featured (`true`/`false`). */
    @get:Input public abstract val extra: Property<String>

    /** The API root. */
    @get:Input public abstract val apiUrl: Property<String>

    /** Where the token is read from, for the messages; never the token. */
    @get:Input public abstract val tokenSource: Property<String>

    /** The token; read at execution, so it is never part of the configuration cache key. */
    @get:Internal public abstract val token: Property<String>

    /** Files checked in with the build, which must not hold the token. */
    @get:Internal public abstract val checkedIn: ConfigurableFileCollection

    /** Whether to only report. */
    @get:Input
    @get:Option(option = "dry-run", description = "Writes what would be uploaded to build/reports/sculk/ and sends nothing.")
    public abstract val dryRun: Property<Boolean>

    /** The User-Agent the services ask clients to send. */
    @get:Input public abstract val userAgent: Property<String>

    /** The dry-run report. */
    @get:OutputFile public abstract val report: RegularFileProperty

    /** Uploads, or reports. */
    @TaskAction
    public fun publish() {
        val name = service.get()
        val project = projectId.orNull
            ?: throw GradleException("Set sculk { publish { ${name.lowercase()} { projectId = \"...\" } } } first.")
        val release = Release(
            releaseVersion.get(),
            releaseName.get(),
            changelog.orNull?.asFile?.readText().orEmpty(),
            channel.get(),
            gameVersions.get(),
            file.get().asFile.toPath(),
        )
        val token = token.orNull
        if (token != null) {
            val leaked = Publishing.filesHolding(token, checkedIn.files.map { it.toPath() })
            if (leaked.isNotEmpty()) {
                throw GradleException(
                    "The $name token is written in ${leaked.joinToString { it.fileName.toString() }}, which is checked in. " +
                        "Revoke it, remove it, and pass the new one through ${tokenSource.get()}.",
                )
            }
        }
        val metadata = if (name == MODRINTH) {
            Publishing.modrinthMetadata(release, modrinth(project))
        } else {
            Publishing.hangarMetadata(release, hangar(project))
        }
        if (dryRun.get()) {
            report.get().asFile.apply { parentFile.mkdirs() }.writeText(metadata + "\n")
            logger.lifecycle("Dry run: would upload ${release.file.fileName} to $name project $project; see ${report.get().asFile}.")
            return
        }
        val secret = token ?: throw GradleException("No $name token: set ${tokenSource.get()}.")
        val result = if (name == MODRINTH) {
            Publishing.publishModrinth(release, modrinth(project), secret, userAgent.get())
        } else {
            Publishing.publishHangar(release, hangar(project), secret, userAgent.get())
        }
        when (result) {
            is SculkResult.Success -> logger.lifecycle("Published ${release.version} to $name: ${result.value}")
            is SculkFailure -> throw GradleException(result.describe())
        }
    }

    private fun modrinth(project: String) = ModrinthTarget(apiUrl.get(), project, loaders.get(), extra.get().toBoolean())

    private fun hangar(project: String) = HangarTarget(apiUrl.get(), project, loaders.get().first(), platformVersions.get(), extra.get())

    internal companion object {
        const val MODRINTH = "Modrinth"
        const val HANGAR = "Hangar"
    }
}

/** Registers `sculk { publish { } }`, `publishModrinth`, `publishHangar` and `sculkPublish`. */
internal object SculkPublishing {
    private val CHECKED_IN = listOf("gradle.properties", "build.gradle.kts", "build.gradle", "settings.gradle.kts", "settings.gradle")

    fun register(project: Project, sculk: SculkExtension, jar: Provider<org.gradle.api.file.RegularFile>) {
        val publish = (sculk as ExtensionAware).extensions.create("publish", SculkPublishExtension::class.java)
        val providers = project.providers
        publish.version.convention(sculk.pluginVersion)
        publish.versionName.convention(sculk.pluginName.zip(publish.version) { name, version -> "$name $version" })
        publish.channel.convention(ReleaseChannel.RELEASE)
        publish.gameVersions.convention(sculk.apiVersion.map(Publishing::gameVersions))
        publish.file.convention(jar)
        publish.dryRun.convention(providers.gradleProperty("sculk.publish.dryRun").map { it.toBoolean() }.orElse(false))
        val velocity = sculk.flavour.map { it == PluginFlavour.VELOCITY }
        publish.modrinth.loaders.convention(
            velocity.zip(sculk.foliaSupported) { isVelocity, folia ->
                when {
                    isVelocity -> listOf("velocity")
                    folia -> listOf("paper", "folia")
                    else -> listOf("paper")
                }
            },
        )
        publish.modrinth.featured.convention(false)
        publish.modrinth.tokenVariable.convention("MODRINTH_TOKEN")
        publish.modrinth.apiUrl.convention(Publishing.MODRINTH_API)
        publish.hangar.channel.convention(publish.channel.map { it.name.lowercase().replaceFirstChar(Char::uppercase) })
        publish.hangar.platform.convention(velocity.map { if (it) "VELOCITY" else "PAPER" })
        val velocityMinor = sculk.servers.velocityVersion.map { listOf(it.split('.').take(2).joinToString(".")) }
        publish.hangar.platformVersions.convention(
            velocity.flatMap { isVelocity -> if (isVelocity) velocityMinor else publish.gameVersions },
        )
        publish.hangar.tokenVariable.convention("HANGAR_TOKEN")
        publish.hangar.apiUrl.convention(Publishing.HANGAR_API)

        val settingsDir = project.layout.settingsDirectory
        val checkedIn = project.files(
            CHECKED_IN.map(project.layout.projectDirectory::file) + CHECKED_IN.map(settingsDir::file) +
                settingsDir.file("gradle/libs.versions.toml"),
        )
        val userAgent = "sculk-gradle-plugin/${Defaults.sculkVersion} (+https://docs.sculk.studio)"
        val reports = project.layout.buildDirectory.dir("reports/sculk")

        fun configure(task: SculkPublishTask, service: String, variable: Provider<String>, property: String) {
            task.group = "sculk publishing"
            task.service.set(service)
            task.releaseVersion.set(publish.version)
            task.releaseName.set(publish.versionName)
            task.channel.set(publish.channel)
            task.gameVersions.set(publish.gameVersions)
            task.changelog.set(publish.changelog)
            task.file.set(publish.file)
            task.dryRun.convention(publish.dryRun)
            task.dependsOn(project.provider { if (task.dryRun.get()) emptyList() else listOf(project.tasks.named("check")) })
            task.userAgent.set(userAgent)
            task.checkedIn.from(checkedIn)
            task.tokenSource.set(variable.map { "the environment variable $it or the Gradle property $property" })
            task.token.set(variable.flatMap { providers.environmentVariable(it) }.orElse(providers.gradleProperty(property)))
            task.report.set(reports.map { it.file("publish-${service.lowercase()}.json") })
        }

        val modrinth = project.tasks.register("publishModrinth", SculkPublishTask::class.java) {
            it.description = "Uploads the plugin jar to Modrinth."
            configure(it, SculkPublishTask.MODRINTH, publish.modrinth.tokenVariable, "modrinth.token")
            it.projectId.set(publish.modrinth.projectId)
            it.loaders.set(publish.modrinth.loaders)
            it.platformVersions.set(emptyList())
            it.extra.set(publish.modrinth.featured.map { featured -> featured.toString() })
            it.apiUrl.set(publish.modrinth.apiUrl)
        }
        val hangar = project.tasks.register("publishHangar", SculkPublishTask::class.java) {
            it.description = "Uploads the plugin jar to Hangar."
            configure(it, SculkPublishTask.HANGAR, publish.hangar.tokenVariable, "hangar.token")
            it.projectId.set(publish.hangar.projectId)
            it.loaders.set(publish.hangar.platform.map { platform -> listOf(platform) })
            it.platformVersions.set(publish.hangar.platformVersions)
            it.extra.set(publish.hangar.channel)
            it.apiUrl.set(publish.hangar.apiUrl)
        }
        project.tasks.register("sculkPublish") { task ->
            task.group = "sculk publishing"
            task.description = "Uploads the plugin jar to every service with a projectId."
            task.dependsOn(
                publish.modrinth.projectId.map { listOf(modrinth) }.orElse(emptyList()),
                publish.hangar.projectId.map { listOf(hangar) }.orElse(emptyList()),
            )
        }
    }
}
