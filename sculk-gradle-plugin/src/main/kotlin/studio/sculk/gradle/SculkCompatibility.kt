package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import studio.sculk.annotation.SculkStable
import studio.sculk.tooling.MinecraftVersions
import studio.sculk.tooling.PluginFlavour
import studio.sculk.tooling.compat.ApiClasspath
import studio.sculk.tooling.compat.CompatibilityAnalysis
import studio.sculk.tooling.compat.CompatibilityReport
import studio.sculk.tooling.compat.PaperApiIndex
import studio.sculk.tooling.compat.ReferenceScanner
import java.io.File

/**
 * Checks the plugin's own compiled classes against the Paper API of every anchor Sculk pins, from the plugin's
 * `apiVersion` to the newest, with the index this plugin ships (no network), and writes a text and a JSON report.
 * It reports; the Doctor's SD007 fails the build. Libraries are not checked: Sculk's own modules adapt to the
 * server they run on.
 */
@SculkStable
@CacheableTask
public abstract class SculkCompatibility : DefaultTask() {
    @get:Input public abstract val flavour: Property<PluginFlavour>

    @get:Input @get:Optional
    public abstract val apiVersion: Property<String>

    /** The jar of the plugin's own classes, without shaded libraries. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    public abstract val pluginClasses: RegularFileProperty

    /** The Paper (or Folia) API jars the plugin compiles against; their class hierarchy resolves inherited members. */
    @get:Classpath public abstract val apiJars: ConfigurableFileCollection

    /** Symbols the plugin guards itself (`sculk { compatibility { ignore() } }`). */
    @get:Input public abstract val ignored: ListProperty<String>

    @get:OutputFile public abstract val textReport: RegularFileProperty

    @get:OutputFile public abstract val jsonReport: RegularFileProperty

    /** Writes the text and JSON reports and logs a warning for each finding; never fails the build. */
    @TaskAction
    public fun check() {
        val report = analyse(flavour.get(), apiVersion.orNull, pluginClasses.get().asFile, apiJars.files.toList(), ignored.get())
        val text = report?.toText() ?: "Sculk compatibility: a Velocity plugin has no Paper API to check.\n"
        textReport.get().asFile.apply { parentFile.mkdirs() }.writeText(text)
        jsonReport.get().asFile.apply { parentFile.mkdirs() }.writeText(report?.toJson() ?: "{\"skipped\": \"velocity\"}\n")
        if (report?.entries.isNullOrEmpty()) logger.info(text) else logger.warn(text)
    }

    internal companion object {
        /** The report for a plugin, or null for a Velocity plugin. The Doctor calls this too, so both agree. */
        fun analyse(
            flavour: PluginFlavour,
            apiVersion: String?,
            classes: File,
            apiJars: List<File>,
            ignored: List<String>,
        ): CompatibilityReport? {
            if (flavour == PluginFlavour.VELOCITY) return null
            val version = apiVersion?.takeIf(MinecraftVersions::isApiVersion) ?: MinecraftVersions.SCULK_FLOOR
            return ApiClasspath(apiJars).use { api ->
                CompatibilityAnalysis.analyse(ReferenceScanner.scanJar(classes), api::find, PaperApiIndex.bundled(), version, ignored)
            }
        }

        /** Whether a resolved compile dependency is a server API jar whose hierarchy the analysis reads. */
        fun isServerApi(group: String, module: String): Boolean =
            (group == "io.papermc.paper" || group == "dev.folia" || group == "io.canvasmc.canvas") && module.endsWith("-api")
    }
}
