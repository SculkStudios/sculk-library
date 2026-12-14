package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Writes the notice a jar that bundles third-party code carries: every bundled component with its licence in
 * `META-INF/<module>/THIRD-PARTY.txt`, and the licence texts beside it. A component missing from [LICENCES]
 * fails the task, so nothing new is bundled before someone has read its licence (LICENSING.md).
 */
@CacheableTask
abstract class BundledLicences : DefaultTask() {
    /** Bundled components as `group:name:version`, Sculk's own modules included. */
    @get:Input
    abstract val components: ListProperty<String>

    /** Groups the jar leaves out because the proxy provides them. */
    @get:Input
    abstract val excludedGroups: SetProperty<String>

    /** One `<licence id>.txt` per licence in [LICENCES] other than Sculk's own. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val licenceTexts: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val sculkLicence: RegularFileProperty

    /** The module whose jar carries the notice; it names the notice's directory. */
    @get:Input
    abstract val module: Property<String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    init {
        excludedGroups.convention(emptySet())
    }

    @TaskAction
    fun write() {
        val bundled = components.get().filter { it.substringBefore(':') !in excludedGroups.get() }.distinct().sorted()
        val unknown = bundled.filter { licenceOf(it) == null }
        if (unknown.isNotEmpty()) {
            throw GradleException(
                "Bundled components with no recorded licence (read each one, then add it to BundledLicences.LICENCES and " +
                    "LICENSING.md):\n" + unknown.joinToString("\n") { "  $it" },
            )
        }
        val directory = outputDirectory.get().asFile.resolve("META-INF/${module.get()}").apply {
            deleteRecursively()
            mkdirs()
        }
        val lines = bundled.map { "$it  ${licenceOf(it)}" }
        directory.resolve("THIRD-PARTY.txt").writeText(
            "${module.get()} bundles these components unmodified and unrelocated. Each keeps its own licence;\n" +
                "the texts are in this directory.\n\n" + lines.joinToString("\n", postfix = "\n"),
        )
        directory.resolve("LICENSE-$SCULK_LICENCE.txt").writeText(sculkLicence.get().asFile.readText())
        val needed = bundled.mapNotNull(::licenceOf).toSet() - SCULK_LICENCE
        val texts = licenceTexts.asFileTree.files.associateBy { it.nameWithoutExtension }
        needed.forEach { licence ->
            val text = texts[licence] ?: throw GradleException("No licence text $licence.txt among ${texts.keys}.")
            directory.resolve("LICENSE-$licence.txt").writeText(text.readText())
        }
    }

    companion object {
        private const val SCULK_LICENCE = "MIT"

        // Read from each component's POM and repository; the allow-list check (checkLicense) is the second gate.
        private val LICENCES = mapOf(
            "org.jetbrains.kotlin:kotlin-stdlib" to "Apache-2.0",
            "org.jetbrains:annotations" to "Apache-2.0",
            "org.jetbrains.kotlinx:kotlinx-coroutines-core" to "Apache-2.0",
            "org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm" to "Apache-2.0",
            "org.jetbrains.kotlinx:kotlinx-serialization-core" to "Apache-2.0",
            "org.jetbrains.kotlinx:kotlinx-serialization-core-jvm" to "Apache-2.0",
            "org.jetbrains.kotlinx:kotlinx-serialization-json" to "Apache-2.0",
            "org.jetbrains.kotlinx:kotlinx-serialization-json-jvm" to "Apache-2.0",
            "org.jetbrains.kotlinx:kotlinx-serialization-cbor" to "Apache-2.0",
            "org.jetbrains.kotlinx:kotlinx-serialization-cbor-jvm" to "Apache-2.0",
            "org.snakeyaml:snakeyaml-engine" to "Apache-2.0",
            "com.github.ben-manes.caffeine:caffeine" to "Apache-2.0",
            "com.google.errorprone:error_prone_annotations" to "Apache-2.0",
            "org.jspecify:jspecify" to "Apache-2.0",
            "com.zaxxer:HikariCP" to "Apache-2.0",
        )

        private fun licenceOf(coordinates: String): String? {
            val (group, name) = coordinates.split(':')
            return if (group == "studio.sculk") SCULK_LICENCE else LICENCES["$group:$name"]
        }

        /** Every component reachable from [root], as `group:name:version`; project components carry their module version. */
        fun componentsOf(root: ResolvedComponentResult): List<String> {
            val seen = mutableSetOf<ResolvedComponentResult>()
            val queue = ArrayDeque(listOf(root))
            val found = mutableListOf<String>()
            while (queue.isNotEmpty()) {
                val component = queue.removeFirst()
                if (!seen.add(component)) continue
                if (component !== root) {
                    val version = component.moduleVersion
                    when (val id = component.id) {
                        // A BOM aligns versions and puts no classes in the jar.
                        is ModuleComponentIdentifier -> if (!id.module.endsWith("-bom")) found += "${id.group}:${id.module}:${id.version}"
                        is ProjectComponentIdentifier -> found += "studio.sculk:${version?.name}:${version?.version}"
                    }
                }
                component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { queue.addLast(it.selected) }
            }
            return found
        }
    }
}
