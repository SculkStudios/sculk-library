package studio.sculk.gradle

import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import studio.sculk.tooling.ProvidedApis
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
                ProvidedApis.isServerGroup(group) || (group == SCULK_GROUP && modules.mustShade(name))
            }

        const val SCULK_GROUP: String = "studio.sculk"
    }
}
