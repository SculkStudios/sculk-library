package studio.sculk.gradle

import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import java.net.URI
import java.net.URLClassLoader
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.name
import kotlin.system.exitProcess

/**
 * The entry point the build starts in a JVM of the project's toolchain, away from Gradle: it copies that JDK's
 * classes into a jar for ProGuard, or loads the finished plugin jar and invokes its probe. Only the JDK and the Kotlin
 * standard library are on its class path; the plugin sees neither, only its own libraries.
 */
internal object IsolatedRunner {
    const val JDK = "jdk"
    const val PROBE = "probe"

    /** Exit status for a probe that ran and threw. */
    const val PROBE_FAILED = 1

    /** Exit status for a probe that could not be found or invoked. */
    const val PROBE_MISSING = 2

    private val EXTRA_MODULES = setOf("jdk.unsupported", "jdk.httpserver", "jdk.net", "jdk.management", "jdk.jfr")

    /** This class's jar and the Kotlin standard library's, as the runner's class path. */
    fun classpath(): List<File> =
        listOf(IsolatedRunner::class.java, Unit::class.java).map { File(it.protectionDomain.codeSource.location.toURI()) }.distinct()

    @JvmStatic
    fun main(args: Array<String>) {
        val status = when (args.firstOrNull()) {
            JDK -> jdk(File(args[1]))
            PROBE -> probe(File(args[1]), File(args[2]), args[3], args.getOrNull(4)?.let(::File))
            else -> PROBE_MISSING
        }
        System.out.flush()
        System.err.flush()
        // Ends threads a probe may have left running.
        exitProcess(status)
    }

    private fun jdk(target: File): Int {
        val partial = File(target.path + ".part")
        val modules = FileSystems.getFileSystem(URI.create("jrt:/")).getPath("/modules")
        ZipOutputStream(partial.outputStream().buffered()).use { zip ->
            Files.list(modules).use { listed -> listed.toList() }
                .filter { it.name.startsWith("java.") || it.name in EXTRA_MODULES }
                .sortedBy { it.name }
                .forEach { module -> copyClasses(module, zip) }
        }
        return if (partial.renameTo(target)) 0 else PROBE_MISSING
    }

    private fun copyClasses(module: Path, zip: ZipOutputStream) {
        Files.walk(module).use { walked -> walked.toList() }
            .filter { it.name.endsWith(".class") && it.name != "module-info.class" }
            .forEach { path ->
                zip.putNextEntry(ZipEntry(module.relativize(path).joinToString("/")))
                zip.write(Files.readAllBytes(path))
                zip.closeEntry()
            }
    }

    private fun probe(jar: File, libraryList: File, className: String, probeList: File?): Int {
        fun urls(list: File) = list.readLines().filter { it.isNotBlank() }.map { File(it).toURI().toURL() }.toTypedArray()
        val parent = URLClassLoader(urls(libraryList), ClassLoader.getPlatformClassLoader())
        val plugin = URLClassLoader(arrayOf(jar.toURI().toURL()), parent)
        // A probe from a source set sits above the jar, so it links against the plugin's classes as the jar names them.
        val loader = probeList?.let { URLClassLoader(urls(it), plugin) } ?: plugin
        Thread.currentThread().contextClassLoader = plugin
        val type = try {
            Class.forName(className, true, loader)
        } catch (missing: ClassNotFoundException) {
            System.err.println("The probe class $className is not in the ${if (probeList == null) "jar" else "probe's source set"}.")
            return PROBE_MISSING
        } catch (failure: LinkageError) {
            failure.printStackTrace()
            return PROBE_FAILED
        }
        val run = type.methods.firstOrNull { it.name == "run" && it.parameterTypes.contentEquals(arrayOf(Path::class.java)) }
            ?: type.methods.firstOrNull { it.name == "run" && it.parameterCount == 0 }
        if (run == null) {
            System.err.println("$className has no public run() method, without parameters or taking the jar as a Path.")
            return PROBE_MISSING
        }
        val receiver = if (Modifier.isStatic(run.modifiers)) null else type.fields.firstOrNull { it.name == "INSTANCE" }?.get(null)
        if (!Modifier.isStatic(run.modifiers) && receiver == null) {
            System.err.println("$className.run() is neither static nor on a Kotlin object.")
            return PROBE_MISSING
        }
        return try {
            if (run.parameterCount == 0) run.invoke(receiver) else run.invoke(receiver, jar.toPath())
            0
        } catch (failure: InvocationTargetException) {
            (failure.cause ?: failure).printStackTrace()
            PROBE_FAILED
        }
    }
}
