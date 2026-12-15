package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.tooling.Packaging
import studio.sculk.tooling.PluginFlavour
import studio.sculk.tooling.compat.CompatibilityChecks
import studio.sculk.tooling.doctor.BuildChecks
import studio.sculk.tooling.doctor.BuildFacts
import studio.sculk.tooling.doctor.Coordinates
import studio.sculk.tooling.doctor.DoctorReport
import studio.sculk.tooling.doctor.JarFacts
import studio.sculk.tooling.doctor.LoadedLibrary
import studio.sculk.tooling.doctor.PluginJar
import studio.sculk.tooling.doctor.PluginJarCheck
import studio.sculk.tooling.doctor.Relocation

/**
 * Runs the Doctor's build-time checks (`sculk-tooling-core`) over the finished plugin jar and the resolved
 * dependencies, writes a text and a JSON report, and fails when any check reports an error.
 */
@DisableCachingByDefault(because = "It verifies the jar just built and produces only reports.")
@SculkStable
public abstract class SculkDoctor : DefaultTask() {
    @get:Input public abstract val flavour: Property<PluginFlavour>

    @get:Input public abstract val packaging: Property<Packaging>

    @get:Input @get:Optional
    public abstract val apiVersion: Property<String>

    /** The Paper API version the plugin compiles against, if any. */
    @get:Input @get:Optional
    public abstract val compiledPaperApi: Property<String>

    @get:Input public abstract val minimumJava: Property<Int>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    public abstract val pluginJar: RegularFileProperty

    /** `coordinates<TAB>path` of every library the server loads. */
    @get:Input public abstract val libraries: ListProperty<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    public abstract val libraryJars: ConfigurableFileCollection

    /** `group:name:version` of every component shaded into the jar. */
    @get:Input public abstract val shaded: ListProperty<String>

    /** `group:name:version` of every Sculk module on the compile classpath. */
    @get:Input public abstract val sculkModules: ListProperty<String>

    /** `from=to` for each relocation applied while shading. */
    @get:Input public abstract val relocations: ListProperty<String>

    /** The jar of the plugin's own classes, for the compatibility checks SD007 and SD008; they are skipped without it. */
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    public abstract val pluginClasses: RegularFileProperty

    /** The Paper API jars the plugin compiles against. */
    @get:Classpath public abstract val paperApiJars: ConfigurableFileCollection

    /** Symbols the compatibility checks leave out. */
    @get:Input public abstract val compatibilityIgnores: ListProperty<String>

    /** The checks the plugin adds in `sculk { doctor { } }`, run over [pluginJar] after the built-in ones. */
    @get:Internal
    @SculkExperimental
    public abstract val pluginChecks: ListProperty<PluginJarCheck>

    @get:OutputFile public abstract val textReport: RegularFileProperty

    @get:OutputFile public abstract val jsonReport: RegularFileProperty

    /** Writes the text and JSON reports from the build's facts; fails the build when a finding is an error. */
    @TaskAction
    public fun diagnose() {
        val flavour = flavour.get()
        val facts = BuildFacts(
            flavour = flavour,
            packaging = packaging.get(),
            apiVersion = apiVersion.orNull.takeIf { flavour != PluginFlavour.VELOCITY },
            compiledPaperApi = compiledPaperApi.orNull,
            minimumJava = minimumJava.get(),
            pluginJar = JarFacts.scan(pluginJar.get().asFile),
            libraries = libraries.get().map(ResolvedLibrary::decode).mapNotNull { library ->
                Coordinates.parseOrNull(library.coordinates)?.let { LoadedLibrary(it, JarFacts.scan(library.file)) }
            },
            shaded = shaded.get().mapNotNull(Coordinates::parseOrNull),
            sculkModules = sculkModules.get().mapNotNull(Coordinates::parseOrNull),
            relocations = relocations.get().map { Relocation(it.substringBefore('='), it.substringAfter('=')) },
        )
        val build = BuildChecks.run(facts)
        val compatibility = pluginClasses.orNull?.asFile?.let { classes ->
            SculkCompatibility.analyse(flavour, apiVersion.orNull, classes, paperApiJars.files.toList(), compatibilityIgnores.get())
        }
        val compatibilityFindings = compatibility?.let(CompatibilityChecks::run).orEmpty()
        val compatibilityCatalogue = if (compatibility == null) emptyList() else CompatibilityChecks.catalogue()
        val checks = pluginChecks.get()
        val jar = if (checks.isEmpty()) null else PluginJar.read(pluginJar.get().asFile)
        val pluginFindings = jar?.let { finished -> checks.flatMap { it.run(finished, pluginClasses.orNull?.asFile) } }.orEmpty()
        val report = DoctorReport(
            build.findings + compatibilityFindings + pluginFindings,
            BuildChecks.catalogue() + compatibilityCatalogue + checks,
        )
        textReport.get().asFile.apply { parentFile.mkdirs() }.writeText(report.toText())
        jsonReport.get().asFile.apply { parentFile.mkdirs() }.writeText(report.toJson())
        if (report.hasErrors) {
            throw GradleException(report.toText())
        }
        if (report.findings.isNotEmpty()) logger.warn(report.toText()) else logger.info(report.toText())
    }
}
