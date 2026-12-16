package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.jvm.toolchain.JavaLauncher
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault
import studio.sculk.annotation.SculkExperimental
import studio.sculk.diagnostics.Severity
import studio.sculk.tooling.doctor.JarCheck
import studio.sculk.tooling.doctor.JarChecks
import studio.sculk.tooling.doctor.PluginJarCheck
import studio.sculk.tooling.obfuscate.ObfuscationMapping
import java.io.ByteArrayOutputStream
import javax.inject.Inject

/**
 * The plugin's own checks of its finished jar, after shading and obfuscation, which `sculkDoctor` runs with its
 * built-in ones and reports in the same files, and the probe `sculkProbe` invokes from that jar. Every check here is
 * an error when it finds something.
 */
@SculkExperimental
public abstract class DoctorSpec {
    private val declared = mutableListOf<PluginJarCheck>()

    /** Also check classes and package paths under META-INF/versions, even overrides for newer Java releases. */
    public abstract val includeVersioned: Property<Boolean>

    /** Also search resources as UTF-8 for required and forbidden strings. */
    public abstract val includeResources: Property<Boolean>

    /** Packages or paths no entry may lie under, such as `com.nexomc` or `com/vexsoftware/`; add them with [forbidPackages]. */
    public abstract val forbiddenPackages: SetProperty<String>

    /** Strings no class's constant pool may contain; add them with [forbidStrings]. */
    public abstract val forbiddenStrings: SetProperty<String>

    /** Strings some class's constant pool must contain, such as a marketplace placeholder; add them with [requireStrings]. */
    public abstract val requiredStrings: SetProperty<String>

    /** Original package to the package it must be relocated to; add them with [relocated]. */
    public abstract val relocations: MapProperty<String, String>

    /** The newest class-file major version a class may have (65 is Java 21). SD001 already holds the jar to the plugin's Java. */
    public abstract val maxClassVersion: Property<Int>

    /** Whether the plugin metadata must declare `sculk { pluginVersion }`; set by [requireMetadataVersion]. Defaults to false. */
    public abstract val metadataVersion: Property<Boolean>

    /** Versions released before this build, which no plugin metadata file may still name; add them with [metadataVersionNot]. */
    public abstract val previousVersions: SetProperty<String>

    /** Classes that must keep their names through obfuscation; add them with [keptNames]. */
    public abstract val keptClasses: SetProperty<String>

    /** Packages obfuscation must have emptied by renaming their classes; add them with [renamed]. */
    public abstract val renamedPackages: SetProperty<String>

    /** The only packages classes may lie under, the plugin's own and the shaded ones it allows; add them with [onlyPackages]. */
    public abstract val allowedPackages: SetProperty<String>

    /** The class `sculkProbe` loads, from the finished jar or from [probeSourceSet], and whose `run` it invokes; set by [probe]. */
    public abstract val probeClass: Property<String>

    /**
     * The source set whose classes hold [probeClass], such as `test`, when the probe loads the finished jar from outside
     * it rather than shipping inside it; set by [probe] with a source set.
     */
    public abstract val probeSourceSet: Property<String>

    /**
     * Adds the check [id], namespaced as `myplugin:what-it-checks`: [check] returns one message per problem, each an
     * error finding whose fix is to change what the message names. [check] must not capture the build script.
     */
    public fun check(id: String, check: JarCheck) {
        check(id, Severity.ERROR, "Change what the message names, or the check $id in the build script.", check)
    }

    /** Adds the check [id], whose messages are findings of [severity] that [fix] says how to resolve. */
    public fun check(id: String, severity: Severity, fix: String, check: JarCheck) {
        JarChecks.idProblem(id)?.let { throw IllegalArgumentException("sculk { doctor { check } }: $it") }
        require(declared.none { it.id == id }) { "sculk { doctor { check } }: the check $id is declared twice." }
        declared += PluginJarCheck(id, severity, fix, check)
    }

    /** Fails the build when any entry lies under one of [prefixes], given as packages or paths. */
    public fun forbidPackages(vararg prefixes: String) {
        forbiddenPackages.addAll(*prefixes)
    }

    /** Fails the build when any class's constant pool holds a string containing one of [values]. */
    public fun forbidStrings(vararg values: String) {
        forbiddenStrings.addAll(*values)
    }

    /** Fails the build unless some class's constant pool holds a string containing each of [values]. */
    public fun requireStrings(vararg values: String) {
        requiredStrings.addAll(*values)
    }

    /** Fails the build unless the package [from] was relocated to [to]: something lies under [to], nothing under [from]. */
    public fun relocated(from: String, to: String) {
        relocations.put(from, to)
    }

    /** Fails the build unless the plugin metadata in the jar declares the version `sculk { pluginVersion }` holds. */
    public fun requireMetadataVersion() {
        metadataVersion.set(true)
    }

    /**
     * Fails the build when any plugin metadata file in the jar still names one of [versions], released before this
     * build: as its version, or anywhere in its text, such as a description that names a release.
     */
    public fun metadataVersionNot(vararg versions: String) {
        previousVersions.addAll(*versions)
    }

    /**
     * Fails the build unless each of [classes], binary names such as `com.example.Shop`, is in the jar under its own name,
     * and each Bukkit event among them keeps its static `getHandlerList()`. A name ending in `.*` stands for every class
     * in that package and below in the plain plugin jar, including generated and nested classes.
     */
    public fun keptNames(vararg classes: String) {
        keptClasses.addAll(*classes)
    }

    /** Fails the build when any class lies under one of [packages], which obfuscation must have renamed: proof that it ran. */
    public fun renamed(vararg packages: String) {
        renamedPackages.addAll(*packages)
    }

    /** Fails the build when any class lies outside [prefixes], the plugin's own packages and the shaded ones it allows. */
    public fun onlyPackages(vararg prefixes: String) {
        allowedPackages.addAll(*prefixes)
    }

    /**
     * Has `sculkProbe`, part of `check`, load [className] from the finished jar, beside the plugin's libraries, and
     * invoke its public `run()` without arguments: a static method, a method of a Kotlin `object`, or a top-level
     * function in a file whose facade class is [className]. A throw fails the build, with the stack trace read back
     * through the obfuscation mapping. Under obfuscation the class and its `run` keep their names.
     */
    public fun probe(className: String) {
        probeClass.set(className)
        probeSourceSet.set(null as String?)
    }

    /**
     * Has `sculkProbe`, part of `check`, run [className] from the compiled classes of [sourceSet], such as `test`, so the
     * probe never ships in the jar. It is loaded in a class loader whose parent holds the finished jar beside the plugin's
     * libraries, so it links against the plugin's classes under the names they have in that jar. Only the source set's own
     * classes and resources are added, not its dependencies. Its public `run`, static, on a Kotlin
     * `object` or top-level, takes the finished jar as a `java.nio.file.Path` or nothing. A throw fails the build. The
     * probe sees the plugin's libraries as they were before shading, so it reaches relocated code through the plugin's
     * own kept classes or by reflection on the jar.
     */
    public fun probe(className: String, sourceSet: String) {
        probeClass.set(className)
        probeSourceSet.set(sourceSet)
    }

    /** Every check declared here, built-in ones included, for a plugin at [pluginVersion]. */
    internal fun pluginChecks(pluginVersion: String): List<PluginJarCheck> = buildList {
        val versioned = includeVersioned.getOrElse(false)
        val resources = includeResources.getOrElse(false)
        addAll(declared)
        forbiddenPackages.get().takeIf { it.isNotEmpty() }?.let { add(JarChecks.forbiddenPackages(it, versioned)) }
        forbiddenStrings.get().takeIf { it.isNotEmpty() }?.let { add(JarChecks.forbiddenStrings(it, versioned, resources)) }
        requiredStrings.get().takeIf { it.isNotEmpty() }?.let { add(JarChecks.requiredStrings(it, versioned, resources)) }
        relocations.get().takeIf { it.isNotEmpty() }?.let { add(JarChecks.relocated(it, versioned)) }
        maxClassVersion.orNull?.let { add(JarChecks.maxClassVersion(it, versioned)) }
        if (metadataVersion.getOrElse(false)) add(JarChecks.metadataVersion(pluginVersion))
        previousVersions.get().takeIf { it.isNotEmpty() }?.let { add(JarChecks.metadataVersionNot(it)) }
        keptClasses.get().takeIf { it.isNotEmpty() }?.let { add(JarChecks.keptNames(it, versioned)) }
        renamedPackages.get().takeIf { it.isNotEmpty() }?.let { add(JarChecks.renamed(it, versioned)) }
        allowedPackages.get().takeIf { it.isNotEmpty() }?.let { add(JarChecks.onlyPackages(it, versioned)) }
    }
}

/**
 * Loads the finished plugin jar in a JVM of the project's toolchain, in a class loader whose parent holds only the
 * plugin's libraries and server API, and invokes the probe `sculk { doctor { probe() } }` names. A probe from a source set
 * ([probeClasses]) is loaded in a class loader of its own whose parent holds the jar. Fails the build when
 * the probe throws, with the stack trace deobfuscated through [mappingFile] when there is one.
 */
@DisableCachingByDefault(because = "It runs the plugin's own code, which is quick and whose effects Gradle cannot see.")
@SculkExperimental
public abstract class SculkProbe : DefaultTask() {
    /** The jar the server loads, obfuscated when the plugin is. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    public abstract val pluginJar: RegularFileProperty

    /** The libraries and APIs the plugin's classes link against at run time. */
    @get:Classpath public abstract val libraries: ConfigurableFileCollection

    @get:Input public abstract val probeClass: Property<String>

    /** The compiled classes and resources of the source set the probe lives in; empty when it ships in the jar. */
    @get:Classpath public abstract val probeClasses: ConfigurableFileCollection

    /** The obfuscation mapping, to read a failing probe's stack trace back. */
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NONE)
    public abstract val mappingFile: RegularFileProperty

    @get:Nested public abstract val javaLauncher: Property<JavaLauncher>

    @get:OutputFile public abstract val report: RegularFileProperty

    @get:Inject protected abstract val execOperations: ExecOperations

    /** Runs the probe; fails the build when it cannot be found or throws. */
    @TaskAction
    public fun probe() {
        val list = temporaryDir.resolve("libraries.txt")
        list.writeText(libraries.files.filter { it.exists() }.joinToString("\n", postfix = "\n") { it.absolutePath })
        val probeList = temporaryDir.resolve("probe-classes.txt")
        probeList.writeText(probeClasses.files.filter { it.exists() }.joinToString("\n", postfix = "\n") { it.absolutePath })
        val output = ByteArrayOutputStream()
        val errors = ByteArrayOutputStream()
        val result = execOperations.javaexec { spec ->
            spec.executable = javaLauncher.get().executablePath.asFile.absolutePath
            spec.classpath(IsolatedRunner.classpath())
            spec.mainClass.set(IsolatedRunner::class.java.name)
            spec.args(IsolatedRunner.PROBE, pluginJar.get().asFile.absolutePath, list.absolutePath, probeClass.get())
            if (!probeClasses.isEmpty) spec.args(probeList.absolutePath)
            spec.workingDir = temporaryDir
            spec.standardOutput = output
            spec.errorOutput = errors
            spec.isIgnoreExitValue = true
        }
        val printed = output.toString(Charsets.UTF_8)
        if (printed.isNotBlank()) logger.info(printed)
        val trace = mappingFile.orNull?.asFile?.takeIf { it.isFile }?.let { mapping ->
            ObfuscationMapping.parse(mapping.readText()).deobfuscate(errors.toString(Charsets.UTF_8))
        } ?: errors.toString(Charsets.UTF_8)
        val outcome = when (result.exitValue) {
            0 -> "The probe ${probeClass.get()} passed.\n"
            IsolatedRunner.PROBE_FAILED -> "The probe ${probeClass.get()} failed in ${pluginJar.get().asFile.name}:\n$trace"
            else -> "The probe ${probeClass.get()} could not run: $trace"
        }
        report.get().asFile.apply { parentFile.mkdirs() }.writeText(outcome)
        if (result.exitValue != 0) throw GradleException(outcome.trimEnd())
        logger.info(outcome.trimEnd())
    }
}
