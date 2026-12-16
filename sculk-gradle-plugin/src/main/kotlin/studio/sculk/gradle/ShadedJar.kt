package studio.sculk.gradle

import com.github.jengelman.gradle.plugins.shadow.tasks.MinimizeTool
import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import com.github.jengelman.gradle.plugins.shadow.transformers.CacheableTransformer
import com.github.jengelman.gradle.plugins.shadow.transformers.ResourceTransformer
import com.github.jengelman.gradle.plugins.shadow.transformers.TransformerContext
import org.apache.tools.zip.ZipEntry
import org.apache.tools.zip.ZipOutputStream
import org.gradle.api.DefaultTask
import org.gradle.api.artifacts.Configuration
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.FileCollection
import org.gradle.api.file.FileTreeElement
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.logging.Logging
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Property
import org.gradle.api.provider.Provider
import org.gradle.api.specs.Spec
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import studio.sculk.tooling.MinimizeRules
import studio.sculk.tooling.TestFakes
import java.io.File
import javax.inject.Inject

/**
 * Every distinct licence and notice text the shaded libraries carry at one path, such as `META-INF/LICENSE`, written
 * once each into that path. The jar's default duplicate handling keeps only the first library's file, which drops the
 * licences of the others.
 */
@CacheableTransformer
internal abstract class MergedLicenceTexts @Inject constructor(final override val objectFactory: ObjectFactory) : ResourceTransformer {
    private val texts = sortedMapOf<String, LinkedHashSet<String>>()

    override fun canTransformResource(element: FileTreeElement): Boolean = LICENCE_FILE.matches(element.path)

    override fun transform(context: TransformerContext) {
        val text = context.inputStream.readBytes().toString(Charsets.UTF_8).trim()
        if (text.isNotEmpty()) texts.getOrPut(context.path) { linkedSetOf() }.add(text)
    }

    override fun hasTransformedResource(): Boolean = texts.isNotEmpty()

    override fun modifyOutputStream(os: ZipOutputStream, preserveFileTimestamps: Boolean) {
        texts.forEach { (path, distinct) ->
            val entry = ZipEntry(path)
            if (!preserveFileTimestamps) entry.time = ShadowJar.CONSTANT_TIME_FOR_ZIP_ENTRIES
            os.putNextEntry(entry)
            os.write((distinct.joinToString(SEPARATOR) + "\n").toByteArray(Charsets.UTF_8))
            os.closeEntry()
        }
        texts.clear()
    }

    companion object {
        /** The paths Gradle must let through to the transformer, which would otherwise drop every copy after the first. */
        val PATTERNS: List<String> = listOf("LICENSE", "LICENCE", "NOTICE", "COPYING").flatMap { name ->
            listOf("META-INF/$name*", "META-INF/${name.lowercase()}*")
        }

        private val LICENCE_FILE = Regex("META-INF/(?i:licen[cs]e|notice|copying)[^/]*")
        private const val SEPARATOR = "\n\n----------------------------------------------------------------\n\n"
    }
}

/**
 * Matches Sculk's test fakes, which no server runs, to leave them out of the plugin jar; nothing once a class in
 * [contents], the plugin's own and those of its shaded libraries, uses one outside the fakes themselves.
 */
internal class UnusedTestFakes(private val contents: FileCollection) : Spec<FileTreeElement> {
    @Transient private var used: Boolean? = null

    override fun isSatisfiedBy(element: FileTreeElement): Boolean = TestFakes.isFake(element.path) && !inUse()

    private fun inUse(): Boolean = used ?: contents.files.any(TestFakes::usedIn).also { used = it }
}

/**
 * Writes the jar of extra roots `sculk { minimize() }` gives Shadow's analyser: the integration adapters that shaded
 * Sculk modules name only in a string given to `IntegrationLoader.load`, which no bytecode reference reaches.
 */
@CacheableTask
internal abstract class MinimizeRoots : DefaultTask() {
    @get:Input abstract val minimizing: Property<Boolean>

    @get:Classpath abstract val libraries: ConfigurableFileCollection

    @get:OutputFile abstract val rootsJar: RegularFileProperty

    @TaskAction
    fun write() {
        val roots = if (minimizing.get()) libraries.files.flatMap(MinimizeRules::integrationAdapters).toSortedSet() else sortedSetOf()
        roots.forEach { logger.info("minimize keeps {}: Sculk loads it by name", it.replace('/', '.')) }
        MinimizeRules.writeRoots(roots, rootsJar.get().asFile)
    }
}

/**
 * Minimising for `sculk { minimize() }`: Shadow's analyser removes the classes of the shaded libraries that no root
 * reaches. Libraries [MinimizeRules] or the author keep whole are not candidates and become roots, so whatever they
 * reach stays too, as does whatever the integration adapters in [roots] reach.
 */
internal object ShadedMinimize {
    private val logger = Logging.getLogger(ShadedMinimize::class.java)

    fun configure(
        shadow: ShadowJar,
        shade: Configuration,
        enabled: Provider<Boolean>,
        keptByAuthor: Provider<Set<String>>,
        roots: Provider<RegularFile>,
    ) {
        shadow.minimizeJar.set(enabled)
        shadow.minimizeSpec.tool.convention(MinimizeTool.DEPENDENCY_ANALYZER)
        val artifacts = shade.incoming.artifacts.resolvedArtifacts
        val whole = enabled.zip(artifacts.zip(keptByAuthor) { resolved, kept -> resolved to kept }) { on, (resolved, kept) ->
            if (!on) return@zip emptySet<File>()
            resolved.mapNotNull { artifact ->
                val id = artifact.id.componentIdentifier as? ModuleComponentIdentifier
                val reason = if (id != null && (id.group in kept || "${id.group}:${id.module}" in kept)) {
                    "sculk { minimize(...) } keeps it"
                } else {
                    MinimizeRules.keepWhole(id?.group.orEmpty(), artifact.file)
                }
                reason?.let {
                    logger.info("minimize keeps {} whole: {}", artifact.id.componentIdentifier.displayName, it)
                    artifact.file
                }
            }.toSet()
        }
        shadow.toMinimize.setFrom(
            enabled.zip(artifacts.zip(whole) { resolved, kept -> resolved to kept }) { on, (resolved, kept) ->
                if (on) resolved.map { it.file }.filterNot(kept::contains) else emptyList()
            },
        )
        shadow.apiJars.from(whole, roots)
    }
}
