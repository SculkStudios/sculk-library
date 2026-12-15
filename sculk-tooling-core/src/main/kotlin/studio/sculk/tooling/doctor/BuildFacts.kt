package studio.sculk.tooling.doctor

import studio.sculk.annotation.SculkInternal
import studio.sculk.tooling.BuildTool
import studio.sculk.tooling.IntegrationUpstreams
import studio.sculk.tooling.Packaging
import studio.sculk.tooling.PluginFlavour
import java.io.DataInputStream
import java.io.File
import java.util.zip.ZipFile

/** `group:name:version` of a resolved component. */
@SculkInternal
public data class Coordinates(val group: String, val name: String, val version: String) {
    override fun toString(): String = "$group:$name:$version"

    @SculkInternal
    public companion object {
        /** Reads the component version after any Maven extension and classifier. */
        public fun parseOrNull(text: String): Coordinates? {
            val parts = text.split(':')
            return if (parts.size >= 3 && parts.none(String::isBlank)) Coordinates(parts[0], parts[1], parts.last()) else null
        }
    }
}

/** A Shadow-style relocation of the package [from] to [to], both dotted. */
@SculkInternal
public data class Relocation(val from: String, val to: String)

/** What the Doctor needs to know about one jar. */
@SculkInternal
public data class JarFacts(
    val name: String,
    /** Every entry path in the jar. */
    val entries: Set<String>,
    /** The highest class-file major version outside `META-INF/versions`, or 0 without classes. */
    val maxClassMajor: Int,
    /** Up to a few classes at [maxClassMajor], to name in a finding. */
    val newestClasses: List<String>,
    /** `META-INF/services` file name to the provider class names it lists. */
    val services: Map<String, List<String>>,
    /** Integration module to the packages it links against and never ships, from its file under [IntegrationUpstreams.DIRECTORY]. */
    val upstreams: Map<String, List<String>> = emptyMap(),
) {
    @SculkInternal
    public companion object {
        private const val SAMPLE = 3
        private const val MAJOR_VERSION_OFFSET = 6L

        /** Reads [file]; an unreadable or missing file is a jar with nothing in it. */
        public fun scan(file: File): JarFacts {
            if (!file.isFile) return JarFacts(file.name, emptySet(), 0, emptyList(), emptyMap())
            return ZipFile(file).use { zip ->
                val entries = zip.entries().asSequence().filterNot { it.isDirectory }.toList()
                val versions = entries.filter { it.name.endsWith(".class") && !it.name.startsWith("META-INF/versions/") }
                    .associate { entry ->
                        entry.name to DataInputStream(zip.getInputStream(entry)).use { input ->
                            input.skipNBytes(MAJOR_VERSION_OFFSET)
                            input.readUnsignedShort()
                        }
                    }
                val max = versions.values.maxOrNull() ?: 0
                val services = entries.filter { it.name.startsWith("META-INF/services/") && it.name.count { c -> c == '/' } == 2 }
                    .associate { entry ->
                        entry.name.removePrefix("META-INF/services/") to zip.getInputStream(entry).use { input ->
                            input.readBytes().toString(Charsets.UTF_8).lineSequence()
                                .map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.toList()
                        }
                    }
                JarFacts(
                    name = file.name,
                    entries = entries.map { it.name }.toSet(),
                    maxClassMajor = max,
                    newestClasses = versions.filterValues { it == max }.keys.sorted().take(SAMPLE),
                    services = services,
                    upstreams = entries.filter { IntegrationUpstreams.isDeclaration(it.name) }.associate { entry ->
                        IntegrationUpstreams.moduleOf(entry.name) to
                            IntegrationUpstreams.parse(zip.getInputStream(entry).use { it.readBytes() }.toString(Charsets.UTF_8))
                    },
                )
            }
        }
    }
}

/** A library the server loads for the plugin, and its jar as resolved by the build. */
@SculkInternal
public data class LoadedLibrary(val coordinates: Coordinates, val jar: JarFacts)

/** Everything the build-time checks read. Build tools collect it; no check touches the file system. */
@SculkInternal
public data class BuildFacts(
    val flavour: PluginFlavour,
    val packaging: Packaging,
    /** The `api-version` the metadata declares, or null when none is declared. */
    val apiVersion: String?,
    /** The version of the Paper API artifact the plugin compiles against, or null when there is none. */
    val compiledPaperApi: String?,
    /** The oldest Java the plugin's servers run on. */
    val minimumJava: Int,
    /** The finished plugin jar. */
    val pluginJar: JarFacts,
    /** The libraries the metadata or the generated loader asks the server for. */
    val libraries: List<LoadedLibrary>,
    /** The components whose classes went into the jar. */
    val shaded: List<Coordinates>,
    /** The Sculk modules the plugin compiles against. */
    val sculkModules: List<Coordinates>,
    /** The relocations applied while shading. */
    val relocations: List<Relocation>,
    /** The build tool that collected the facts; findings name the setting that fixes them there. */
    val tool: BuildTool = BuildTool.GRADLE,
)
