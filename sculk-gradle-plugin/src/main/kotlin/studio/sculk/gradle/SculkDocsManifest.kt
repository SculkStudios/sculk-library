package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.plugins.JavaPlugin
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.SourceSet
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.jvm.toolchain.JavaLauncher
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.process.ExecOperations
import studio.sculk.annotation.SculkExperimental
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import java.net.URLClassLoader
import javax.inject.Inject
import kotlin.system.exitProcess

/**
 * Writes `docs-manifest.json`, the plugin's config keys, permissions, commands and placeholders as data for a docs
 * site, by running the function `sculk { docsManifest() }` names on the test runtime class path, in a JVM of the
 * project's toolchain. The function builds a `DocsManifest` from the plugin's own declarations, its config
 * serializers with their defaults, its permission groups and command specs, so it runs code: no reading of class
 * files could see a default value. The test class path keeps that function out of the plugin jar and gives it the
 * published fakes.
 */
@CacheableTask
@SculkExperimental
public abstract class SculkDocsManifest : DefaultTask() {
    /** The test runtime class path, with the plugin's classes, and the server API it compiles against. */
    @get:Classpath public abstract val classpath: ConfigurableFileCollection

    /** The class whose public `manifest()` returns the `DocsManifest`; the task is skipped while it is absent. */
    @get:Input
    @get:Optional
    public abstract val manifestClass: Property<String>

    @get:Input public abstract val pluginName: Property<String>

    @get:Input public abstract val pluginVersion: Property<String>

    /** The revision the manifest describes, such as a short commit hash; null when the build has none. */
    @get:Input
    @get:Optional
    public abstract val source: Property<String>

    @get:Nested public abstract val javaLauncher: Property<JavaLauncher>

    @get:OutputFile public abstract val manifest: RegularFileProperty

    @get:Inject protected abstract val execOperations: ExecOperations

    /** Runs the manifest function and writes its JSON; fails the build when it cannot be found or throws. */
    @TaskAction
    public fun write() {
        val list = temporaryDir.resolve("classpath.txt")
        list.writeText(classpath.files.filter { it.exists() }.joinToString("\n", postfix = "\n") { it.absolutePath })
        val target = manifest.get().asFile.apply { parentFile.mkdirs() }
        val errors = ByteArrayOutputStream()
        val result = execOperations.javaexec { spec ->
            spec.executable = javaLauncher.get().executablePath.asFile.absolutePath
            spec.classpath(DocsManifestRunner.classpath())
            spec.mainClass.set(DocsManifestRunner::class.java.name)
            spec.args(
                list.absolutePath,
                manifestClass.get(),
                pluginName.get(),
                pluginVersion.get(),
                source.getOrElse(""),
                target.absolutePath,
            )
            spec.workingDir = temporaryDir
            spec.errorOutput = errors
            spec.isIgnoreExitValue = true
        }
        if (result.exitValue != 0) {
            throw GradleException(
                "The docs manifest ${manifestClass.get()}.manifest() could not run:\n${errors.toString(Charsets.UTF_8)}".trimEnd(),
            )
        }
        logger.info("Wrote ${target.name} from ${manifestClass.get()}.")
    }
}

/**
 * Started by [SculkDocsManifest] in a JVM of the project's toolchain with only the JDK and the Kotlin standard library
 * on its own class path: it loads the project's classes in a class loader of their own, invokes `manifest()` and
 * writes what the returned manifest's `json(plugin, version, source)` gives.
 */
internal object DocsManifestRunner {
    const val FAILED = 1
    const val MISSING = 2

    fun classpath(): List<File> =
        listOf(DocsManifestRunner::class.java, Unit::class.java).map { File(it.protectionDomain.codeSource.location.toURI()) }.distinct()

    @JvmStatic
    fun main(args: Array<String>) {
        val status = run(File(args[0]), args[1], args[2], args[3], args[4].ifEmpty { null }, File(args[5]))
        System.err.flush()
        // Ends threads the manifest function may have left running.
        exitProcess(status)
    }

    /** Writes [output] from [className]'s `manifest()` loaded from the entries [classpathList] names; the exit status. */
    fun run(classpathList: File, className: String, plugin: String, version: String, source: String?, output: File): Int {
        val urls = classpathList.readLines().filter { it.isNotBlank() }.map { File(it).toURI().toURL() }
        val loader = URLClassLoader(urls.toTypedArray(), ClassLoader.getPlatformClassLoader())
        Thread.currentThread().contextClassLoader = loader
        val type = try {
            Class.forName(className, true, loader)
        } catch (missing: ClassNotFoundException) {
            System.err.println("The class $className is not on the test runtime class path.")
            return MISSING
        } catch (failure: LinkageError) {
            failure.printStackTrace()
            return FAILED
        }
        val method = type.methods.firstOrNull { it.name == "manifest" && it.parameterCount == 0 }
        if (method == null) {
            System.err.println("$className has no public manifest() method without parameters.")
            return MISSING
        }
        val receiver = if (Modifier.isStatic(method.modifiers)) null else type.fields.firstOrNull { it.name == "INSTANCE" }?.get(null)
        if (!Modifier.isStatic(method.modifiers) && receiver == null) {
            System.err.println("$className.manifest() is neither static nor on a Kotlin object.")
            return MISSING
        }
        return try {
            val manifest = method.invoke(receiver) ?: return MISSING.also { System.err.println("$className.manifest() returned null.") }
            val json = try {
                manifest.javaClass.getMethod("json", String::class.java, String::class.java, String::class.java)
            } catch (notManifest: NoSuchMethodException) {
                System.err.println("$className.manifest() must return a studio.sculk.docs.DocsManifest, not ${manifest.javaClass.name}.")
                return MISSING
            }
            output.writeText(json.invoke(manifest, plugin, version, source) as String)
            0
        } catch (failure: InvocationTargetException) {
            (failure.cause ?: failure).printStackTrace()
            FAILED
        }
    }
}

/** Registers `sculkDocsManifest`, which writes `build/sculk/docs-manifest.json` once `sculk { docsManifest() }` names a class. */
internal fun registerDocsManifest(project: Project, sculk: SculkExtension): TaskProvider<SculkDocsManifest> {
    val sourceSets = project.extensions.getByType(SourceSetContainer::class.java)
    val toolchains = project.extensions.getByType(JavaToolchainService::class.java)
    val toolchain = project.extensions.getByType(JavaPluginExtension::class.java).toolchain
    val revision = project.providers.exec { spec ->
        spec.commandLine("git", "rev-parse", "--short", "HEAD")
        spec.workingDir = project.projectDir
        spec.isIgnoreExitValue = true
    }.standardOutput.asText.map { it.trim() }
    return project.tasks.register("sculkDocsManifest", SculkDocsManifest::class.java) {
        it.group = "sculk"
        it.description = "Writes docs-manifest.json from the function sculk { docsManifest() } names: config, permissions, commands."
        it.classpath.from(
            sourceSets.named(SourceSet.TEST_SOURCE_SET_NAME).map { set -> set.runtimeClasspath },
            project.configurations.named(JavaPlugin.COMPILE_CLASSPATH_CONFIGURATION_NAME),
        )
        it.manifestClass.set(sculk.docsManifestClass)
        it.pluginName.set(sculk.pluginId)
        it.pluginVersion.set(sculk.pluginVersion)
        it.source.set(revision.filter { text -> text.isNotEmpty() })
        it.javaLauncher.convention(toolchains.launcherFor(toolchain))
        it.manifest.set(project.layout.buildDirectory.file("sculk/docs-manifest.json"))
        it.onlyIf("sculk { docsManifest() } names a class") { _ -> sculk.docsManifestClass.isPresent }
    }
}
