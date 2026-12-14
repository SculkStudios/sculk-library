package studio.sculk.gradle

import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import studio.sculk.tooling.PluginLayout
import studio.sculk.tooling.SculkModules
import java.io.File

/** A resolved module artifact as `group:name:version` and its file. */
internal data class ResolvedLibrary(val coordinates: String, val file: File) {
    /** The `coordinates<TAB>path` form tasks take as an input. */
    fun encode(): String = "$coordinates\t${file.absolutePath}"

    companion object {
        fun decode(line: String): ResolvedLibrary = ResolvedLibrary(line.substringBefore('\t'), File(line.substringAfter('\t')))

        /** Every module artifact in [artifacts], in resolution order, one per coordinate. */
        fun of(artifacts: Collection<ResolvedArtifactResult>): List<ResolvedLibrary> = artifacts.mapNotNull { artifact ->
            val id = artifact.id.componentIdentifier as? ModuleComponentIdentifier ?: return@mapNotNull null
            ResolvedLibrary("${id.group}:${id.module}:${id.version}", artifact.file)
        }.distinctBy { it.coordinates }

        /**
         * What the server is asked to load: [artifacts] without what the server provides and without Sculk
         * modules that must be shaded, which are resolved only so their own libraries are listed.
         */
        fun toLoad(artifacts: Collection<ResolvedArtifactResult>, modules: SculkModules): List<ResolvedLibrary> =
            of(artifacts).filterNot { library ->
                val (group, name) = library.coordinates.split(':')
                !PluginLayout.isLoadable(group, name, modules)
            }

        /** `group:name` of every module component reachable from [root], without its version. */
        fun components(root: ResolvedComponentResult): Set<String> {
            val seen = mutableSetOf<ResolvedComponentResult>()
            val queue = ArrayDeque(listOf(root))
            while (queue.isNotEmpty()) {
                val component = queue.removeFirst()
                if (!seen.add(component)) continue
                component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { queue.addLast(it.selected) }
            }
            return seen.mapNotNull { (it.id as? ModuleComponentIdentifier)?.let { id -> "${id.group}:${id.module}" } }.toSet()
        }

        const val SCULK_GROUP: String = PluginLayout.SCULK_GROUP
    }
}
