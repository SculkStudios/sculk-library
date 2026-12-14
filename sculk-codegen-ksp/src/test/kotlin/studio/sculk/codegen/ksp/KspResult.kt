package studio.sculk.codegen.ksp

import com.google.devtools.ksp.impl.KotlinSymbolProcessing
import com.google.devtools.ksp.processing.KSPJvmConfig
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.symbol.FileLocation
import com.google.devtools.ksp.symbol.KSNode
import java.io.File
import java.nio.file.Files

/** What one KSP2 run over some sources produced: the generated Kotlin by file name, and the errors with their lines. */
class KspResult(val generated: Map<String, String>, val errors: List<String>, val exit: KotlinSymbolProcessing.ExitCode) {
    fun file(name: String): String = generated[name] ?: error("No $name among ${generated.keys}; errors: $errors")
}

/**
 * Runs the processor through KSP2 in process, as the Gradle plugin does, over [sources] (file name to
 * Kotlin), with this test's class path as their libraries.
 */
fun ksp(sources: Map<String, String>, options: Map<String, String> = emptyMap()): KspResult {
    val root = Files.createTempDirectory("sculk-ksp").toFile()
    try {
        val sourceDir = File(root, "src").apply { mkdirs() }
        sources.forEach { (name, text) -> File(sourceDir, name).writeText(text.trimIndent()) }
        val errors = mutableListOf<String>()
        val config = KSPJvmConfig.Builder().apply {
            moduleName = "codegen-test"
            sourceRoots = listOf(sourceDir)
            javaSourceRoots = emptyList()
            libraries = System.getProperty("java.class.path").split(File.pathSeparator).filter(String::isNotEmpty).map(::File)
            processorOptions = options
            projectBaseDir = root
            outputBaseDir = File(root, "out")
            cachesDir = File(root, "caches")
            classOutputDir = File(root, "out/classes")
            kotlinOutputDir = File(root, "out/kotlin")
            javaOutputDir = File(root, "out/java")
            resourceOutputDir = File(root, "out/resources")
            jvmTarget = "21"
            jdkHome = File(System.getProperty("java.home"))
            languageVersion = "2.3"
            apiVersion = "2.3"
        }.build()
        val logger = object : KSPLogger {
            override fun logging(message: String, symbol: KSNode?) = Unit

            override fun info(message: String, symbol: KSNode?) = Unit

            override fun warn(message: String, symbol: KSNode?) = Unit

            override fun error(message: String, symbol: KSNode?) {
                val line = (symbol?.location as? FileLocation)?.lineNumber
                errors += if (line == null) message else "$message (line $line)"
            }

            override fun exception(e: Throwable) {
                errors += "exception: $e"
            }
        }
        val exit = KotlinSymbolProcessing(config, listOf(SculkCodegenProvider()), logger).execute()
        val generated = File(root, "out/kotlin").walkTopDown().filter(File::isFile).associate { it.name to it.readText() }
        return KspResult(generated, errors, exit)
    } finally {
        root.deleteRecursively()
    }
}
