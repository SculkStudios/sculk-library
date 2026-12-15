package studio.sculk.tooling

import studio.sculk.annotation.SculkInternal
import java.io.File
import java.io.StringReader
import java.util.Properties
import java.util.zip.ZipFile

/**
 * The packages each Sculk integration module links against and never ships, because the server, a proxy or the
 * integrated plugin provides them at run time. Every integration module declares them in its own
 * `META-INF/sculk/integrations/<module>.properties` (`upstream=` dotted packages, comma separated), which shading
 * copies into the plugin jar; one path per module, so shading never merges two. ProGuard is told not to warn about
 * them, and the Doctor refuses a jar that carries a class under one.
 */
@SculkInternal
public object IntegrationUpstreams {
    /** The jar directory each integration module's file lives in. */
    public const val DIRECTORY: String = "META-INF/sculk/integrations/"

    private const val KEY = "upstream"
    private val PACKAGE = Regex("[a-zA-Z_][a-zA-Z0-9_]*(\\.[a-zA-Z_][a-zA-Z0-9_]*)*")

    /** The packages the properties [text] names; a malformed package is refused, since a typo would silence nothing. */
    public fun parse(text: String): List<String> {
        val properties = Properties().apply { load(StringReader(text)) }
        val packages = properties.getProperty(KEY).orEmpty().split(',').map(String::trim).filter(String::isNotEmpty)
        packages.forEach { require(PACKAGE.matches(it)) { "'$it' in $KEY= is not a dotted package name" } }
        return packages
    }

    /** Module name to its upstream packages, for every integration file the jar [file] carries; empty for a missing file. */
    public fun read(file: File): Map<String, List<String>> {
        if (!file.isFile) return emptyMap()
        return ZipFile(file).use { zip ->
            zip.entries().asSequence().filter { !it.isDirectory && isDeclaration(it.name) }.associate { entry ->
                moduleOf(entry.name) to parse(zip.getInputStream(entry).use { it.readBytes() }.toString(Charsets.UTF_8))
            }.toSortedMap()
        }
    }

    /** Whether the jar entry [path] is an integration module's file. */
    public fun isDeclaration(path: String): Boolean =
        path.startsWith(DIRECTORY) && path.endsWith(".properties") && '/' !in path.removePrefix(DIRECTORY)

    /** The module an integration file at [path] belongs to: its file name without `.properties`. */
    public fun moduleOf(path: String): String = path.removePrefix(DIRECTORY).removeSuffix(".properties")

    /** One `-dontwarn` rule per package of [packages] and every package under it, sorted. */
    public fun dontWarn(packages: Collection<String>): List<String> = packages.toSortedSet().map { "-dontwarn $it.**" }

    /** [packages] as slash-separated path prefixes ending in `/`, as jar entries are compared. */
    public fun paths(packages: Collection<String>): List<String> = packages.toSortedSet().map { it.replace('.', '/') + "/" }
}
