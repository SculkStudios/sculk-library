package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SkipWhenEmpty
import org.gradle.api.tasks.TaskAction
import studio.sculk.annotation.SculkStable
import studio.sculk.tooling.text.TranslationLint

/**
 * Checks the plugin's translation bundles, the `messages_<language>[_<COUNTRY>].properties` files `sculk-text`'s
 * `TranslationFiles` loads, against the default locale's bundle: missing keys, a plural without its `other` form and
 * placeholders a translation drops or invents fail the build; keys the default bundle lacks are reported. Skipped
 * when the directory has no bundle.
 */
@SculkStable
@CacheableTask
public abstract class SculkTranslations : DefaultTask() {
    /** The bundle files; the task reads them from [directory]. */
    @get:InputFiles
    @get:SkipWhenEmpty
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val bundles: ConfigurableFileCollection

    /** The directory holding the bundles. */
    @get:Internal public abstract val directory: DirectoryProperty

    /** How findings name the directory, relative to the project. */
    @get:Input public abstract val displayDirectory: Property<String>

    /** The locale every other bundle is checked against, as `en` or `en_US`. */
    @get:Input public abstract val defaultLocale: Property<String>

    /** The plugin's own theme styles, which a translation may use where the default text does not. */
    @get:Input public abstract val styles: SetProperty<String>

    @get:OutputFile public abstract val report: RegularFileProperty

    /** Writes the report; fails the build when a translation file has an error. */
    @TaskAction
    public fun lint() {
        val findings = TranslationLint.lint(TranslationLint.read(directory.get().asFile.toPath()), defaultLocale.get(), styles.get())
            .map { it.copy(file = "${displayDirectory.get()}/${it.file}") }
        val (errors, warnings) = findings.partition { it.error }
        val counts = "${count(errors.size, "error")}, ${count(warnings.size, "warning")}"
        val summary = "Sculk translations: $counts against ${defaultLocale.get()}"
        report.get().asFile.apply { parentFile.mkdirs() }
            .writeText((listOf(summary) + findings.map { "  $it" }).joinToString("\n", postfix = "\n"))
        warnings.forEach { logger.warn(it.toString()) }
        if (errors.isNotEmpty()) throw GradleException("$summary:\n" + errors.joinToString("\n") { "  $it" })
    }

    private fun count(size: Int, noun: String): String = if (size == 1) "1 $noun" else "$size ${noun}s"
}
