package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.jvm.toolchain.JavaLauncher
import org.gradle.process.ExecOperations
import studio.sculk.annotation.SculkExperimental
import studio.sculk.tooling.IntegrationUpstreams
import studio.sculk.tooling.obfuscate.Obfuscation
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile
import javax.inject.Inject

/**
 * `sculk { obfuscate { } }`: the plugin's own classes are renamed by ProGuard after shading, under every packaging;
 * libraries, Sculk and Kotlin are only read. ProGuard is resolved in the author's build and run as a separate
 * program, so its GPL licence never reaches the plugin jar or this plugin.
 * The plugins a shaded Sculk integration module links against, such as Floodgate, are installed on the server, not
 * on the build classpath; their packages, which each module declares, are not warned about.
 */
@SculkExperimental
public abstract class ObfuscationSpec {
    /** Whether the build obfuscates the plugin's own classes; set by `obfuscate { }`. Defaults to false. */
    public abstract val enabled: Property<Boolean>

    /** The ProGuard version (`com.guardsquare:proguard-base`) the build resolves and runs. Defaults to the one Sculk tests. */
    public abstract val proguardVersion: Property<String>

    /** Class specifications kept whole, names and every member, such as `com.example.api.**`; add them with [keep]. */
    public abstract val keeps: ListProperty<String>

    /** ProGuard rules applied after Sculk's own, one per entry; add them with [rule]. */
    public abstract val rules: ListProperty<String>

    /** Files of ProGuard rules applied after Sculk's own; add them with [rulesFile]. */
    public abstract val rulesFiles: ConfigurableFileCollection

    /**
     * Where ProGuard writes the mapping from original to renamed names. Defaults to
     * `build/sculk/mapping/<jar name>.txt`. Keep it for every release you ship: stack traces from that jar can only be
     * read back with it.
     */
    public abstract val mappingFile: RegularFileProperty

    /** Keeps the classes [classes] (class specifications such as `com.example.api.**`) and all their members by name. */
    public fun keep(vararg classes: String) {
        keeps.addAll(*classes)
    }

    /** Applies the ProGuard rule [text], such as `-keepnames class com.example.Shop`, after Sculk's own. */
    public fun rule(text: String) {
        rules.add(text)
    }

    /** Applies the ProGuard rules in [file], resolved like `project.file`, after Sculk's own. */
    public fun rulesFile(file: Any) {
        rulesFiles.from(file)
    }
}

/**
 * Renames the plugin's own classes in the finished jar with ProGuard, run in its own JVM from [proguardClasspath],
 * and writes the jar the server loads and the mapping. Libraries, the JDK and everything else in the jar are read,
 * never changed; nothing is shrunk or optimised, so string constants stay exactly as compiled.
 */
@CacheableTask
@SculkExperimental
public abstract class SculkObfuscate : DefaultTask() {
    /** The shaded jar, before obfuscation. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    public abstract val inputJar: RegularFileProperty

    /** The jar of the plugin's own classes and resources: its entries are what ProGuard renames. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    public abstract val pluginClasses: RegularFileProperty

    /** Everything the plugin's classes link against: the compile and runtime classpaths. */
    @get:Classpath public abstract val libraries: ConfigurableFileCollection

    /** ProGuard and its dependencies. */
    @get:Classpath public abstract val proguardClasspath: ConfigurableFileCollection

    @get:Input public abstract val keeps: ListProperty<String>

    @get:Input public abstract val rules: ListProperty<String>

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    public abstract val rulesFiles: ConfigurableFileCollection

    /** The probe class `sculkProbe` invokes by name, kept with its `run` method. */
    @get:Input @get:Optional
    public abstract val probeClass: Property<String>

    /** The JVM ProGuard runs on; its JDK classes are the libraries every class links against. */
    @get:Nested public abstract val javaLauncher: Property<JavaLauncher>

    @get:OutputFile public abstract val outputJar: RegularFileProperty

    @get:OutputFile public abstract val mappingFile: RegularFileProperty

    @get:Inject protected abstract val execOperations: ExecOperations

    /** Splits the jar, runs ProGuard over the plugin's own classes and merges the result into [outputJar]. */
    @TaskAction
    public fun obfuscate() {
        val work = temporaryDir
        val program = work.resolve("program.jar")
        val rest = work.resolve("rest.jar")
        val renamed = work.resolve("renamed.jar")
        val own = ZipFile(pluginClasses.get().asFile).use { zip -> zip.entries().asSequence().map { it.name }.toSet() }
        val split = Obfuscation.split(inputJar.get().asFile, own, program, rest)
        val mapping = mappingFile.get().asFile.apply { parentFile.mkdirs() }
        val linked = libraries.files.filter { it.isFile && it.name.endsWith(".jar") }
        // Shaded integration modules sit in the rest of the jar; under LIBRARY_LOADER they are libraries instead.
        val upstreams = (linked + rest).flatMap { IntegrationUpstreams.read(it).values.flatten() }
        val configuration = work.resolve("proguard.pro")
        configuration.writeText(
            Obfuscation.configuration(
                program = program,
                output = renamed,
                libraries = libraries.files.filter { it.exists() } + rest + jdkClasses(work),
                mapping = mapping,
                entryPoints = split.entryPoints,
                probe = probeClass.orNull,
                keeps = keeps.get(),
                rules = rules.get(),
                ruleFiles = rulesFiles.files.toList(),
                upstreams = upstreams,
            ),
        )
        renamed.delete()
        val output = ByteArrayOutputStream()
        val result = execOperations.javaexec { spec ->
            spec.executable = javaLauncher.get().executablePath.asFile.absolutePath
            spec.classpath = proguardClasspath
            spec.mainClass.set(Obfuscation.PROGUARD_MAIN)
            spec.args("-include", "'${configuration.absolutePath}'")
            spec.maxHeapSize = PROGUARD_HEAP
            spec.standardOutput = output
            spec.errorOutput = output
            spec.isIgnoreExitValue = true
        }
        val log = output.toString(Charsets.UTF_8)
        if (result.exitValue != 0 || !renamed.isFile) {
            throw GradleException("ProGuard could not obfuscate the plugin (rules in ${configuration.absolutePath}):\n$log")
        }
        logger.info(log)
        Obfuscation.merge(rest, renamed, outputJar.get().asFile.apply { parentFile.mkdirs() })
        logger.info("Obfuscated {} classes; keep {} for this release's stack traces.", split.programClasses, mapping)
    }

    // The JDK's classes as a jar, read from the launcher's own runtime image; jmods are missing from some JDK builds.
    private fun jdkClasses(work: File): File {
        val metadata = javaLauncher.get().metadata
        val key = (metadata.installationPath.asFile.absolutePath + metadata.javaRuntimeVersion).hashCode().toUInt().toString(16)
        val jar = work.resolve("jdk-${metadata.languageVersion.asInt()}-$key.jar")
        if (jar.isFile) return jar
        val result = execOperations.javaexec { spec ->
            spec.executable = javaLauncher.get().executablePath.asFile.absolutePath
            spec.classpath(IsolatedRunner.classpath())
            spec.mainClass.set(IsolatedRunner::class.java.name)
            spec.args(IsolatedRunner.JDK, jar.absolutePath)
            spec.isIgnoreExitValue = true
        }
        if (result.exitValue != 0 || !jar.isFile) throw GradleException("Could not read the JDK classes of ${metadata.installationPath}.")
        return jar
    }

    private companion object {
        const val PROGUARD_HEAP = "1g"
    }
}
