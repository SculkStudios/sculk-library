package studio.sculk.doctor

import studio.sculk.annotation.SculkInternal
import java.io.IOException
import java.io.InputStream
import java.net.URISyntaxException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.name

/**
 * The reads platform fact sources share. Everything here is read-only and loads no class: jars are
 * opened as zip files and class loaders are asked for resources only, so another plugin's code never
 * runs and none of its classes are defined by the Doctor. Blocking; call on the Async context.
 */
@SculkInternal
public object RuntimeScan {
    private const val CLASS_FILE_OFFSET = 44
    private const val MAJOR_VERSION_OFFSET = 6
    private const val MARKERS = "META-INF/sculk/"

    // Joined at run time: relocation rewrites string constants that look like the relocated packages,
    // and these name other plugins' classes and coordinates, which must stay as written.
    private val SCULK_CORE_CLASS = joined("/", "studio", "sculk", "SculkResult.class")
    private val KOTLIN_CLASS = joined("/", "kotlin", "KotlinVersion.class")
    private val SCULK_GROUP = joined(".", "studio", "sculk")
    private val KOTLIN_GROUP = joined(".", "org", "jetbrains", "kotlin")

    private fun joined(separator: String, vararg parts: String) = parts.joinToString(separator)
    private const val LOG_LIMIT = 8L * 1024 * 1024
    private val METADATA = listOf("paper-plugin.yml", "plugin.yml", "velocity-plugin.json")
    private val YAML_NAME = Regex("""(?m)^name:\s*['"]?([^'"#\r\n]+?)['"]?\s*(#.*)?$""")
    private val JSON_ID = Regex(""""id"\s*:\s*"([^"]+)"""")
    private val FOLIA = Regex("""(?m)^folia-supported:\s*['"]?true['"]?\s*(#.*)?$""")
    private val LIBRARY_ITEM = Regex("""(?m)^\s+-\s*['"]?([^'"\s:]+:[^'"\s:]+:[^'"\s]+)['"]?\s*$""")
    private val DOCTOR_OUTPUT = Regex("""\bSD\d{3}\b|^\s*fix:""")
    private val WARNING_WORDS =
        Regex("""deprecated|experimental|legacy|api-version|maven central|repo1\.maven\.org""", RegexOption.IGNORE_CASE)

    /** What one plugin jar shows without loading any of it. */
    @SculkInternal
    public data class JarContents(
        /** The version of `sculk-core` in the jar when its classes are unrelocated; null otherwise. */
        val unrelocatedSculk: String?,
        /** Whether the jar holds the Kotlin standard library at its own package. */
        val unrelocatedKotlin: Boolean,
        /** The text of the plugin's metadata file, or empty. */
        val metadata: String,
    )

    /** The jar [type] was loaded from, or null when it did not come from a local jar. */
    public fun jarOf(type: Class<*>): Path? = try {
        type.protectionDomain?.codeSource?.location?.toURI()?.let(Path::of)?.takeIf { it.isRegularFile() }
    } catch (_: URISyntaxException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: SecurityException) {
        null
    }

    /** The oldest Java that can load [type], from its class-file version; 0 when its bytes cannot be read. */
    public fun classFileJava(type: Class<*>): Int {
        val stream: InputStream = type.getResourceAsStream("/" + type.name.replace('.', '/') + ".class") ?: return 0
        return try {
            stream.use { input ->
                val header = input.readNBytes(MAJOR_VERSION_OFFSET + 2)
                if (header.size < MAJOR_VERSION_OFFSET + 2) return 0
                val major = (header[MAJOR_VERSION_OFFSET].toInt() and BYTE shl BITS) or (header[MAJOR_VERSION_OFFSET + 1].toInt() and BYTE)
                major - CLASS_FILE_OFFSET
            }
        } catch (_: IOException) {
            0
        }
    }

    private const val BYTE = 0xFF
    private const val BITS = 8

    /** Reads [jar]; a missing or unreadable jar shows nothing. */
    public fun contents(jar: Path?): JarContents {
        if (jar == null || !jar.isRegularFile()) return JarContents(null, false, "")
        return try {
            ZipFile(jar.toFile()).use { zip ->
                val sculk = if (zip.getEntry(SCULK_CORE_CLASS) != null) {
                    zip.getEntry("${MARKERS}sculk-core.properties")?.let { entry -> zip.getInputStream(entry).use(::versionOf) }
                } else {
                    null
                }
                val metadata = METADATA.firstNotNullOfOrNull { name ->
                    zip.getEntry(name)?.let { entry -> zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) } }
                }
                JarContents(sculk, zip.getEntry(KOTLIN_CLASS) != null, metadata.orEmpty())
            }
        } catch (_: ZipException) {
            JarContents(null, false, "")
        } catch (_: IOException) {
            JarContents(null, false, "")
        }
    }

    /** The plugin name a metadata file declares, `name` in YAML or `id` in Velocity's JSON; null when it declares none. */
    public fun declaredName(metadata: String): String? =
        (YAML_NAME.find(metadata) ?: JSON_ID.find(metadata))?.groupValues?.get(1)?.trim()?.takeIf(String::isNotEmpty)

    /** Whether a metadata file sets `folia-supported: true`. */
    public fun foliaSupported(metadata: String): Boolean = FOLIA.containsMatchIn(metadata)

    /** The `group:name:version` entries of a `libraries` list in a Bukkit-style metadata file. */
    public fun declaredLibraries(metadata: String): List<String> {
        val block = metadata.substringAfter("\nlibraries:", "").takeIf(String::isNotEmpty) ?: return emptyList()
        val items = block.lineSequence().drop(1).takeWhile {
            it.isBlank() || it.startsWith(" ") || it.startsWith("\t") || it.startsWith("-")
        }
        return items.mapNotNull { LIBRARY_ITEM.find(" $it")?.groupValues?.get(1) }.toList()
    }

    /**
     * The unrelocated Sculk and Kotlin versions a plugin exposes: the libraries the server loads for it
     * win over what its jar shades, since the library loader is consulted for the classes it holds.
     */
    public fun exposedRuntimes(contents: JarContents, libraries: List<String>): Pair<String?, String?> {
        fun library(group: String, name: String) =
            libraries.map { it.split(':') }.firstOrNull { it.size >= 3 && it[0] == group && it[1] == name }?.get(2)
        val sculk = library(SCULK_GROUP, "sculk-core") ?: contents.unrelocatedSculk
        val kotlin = library(KOTLIN_GROUP, "kotlin-stdlib")
            ?: if (contents.unrelocatedKotlin) InstalledPlugin.UNKNOWN else null
        return sculk to kotlin
    }

    /**
     * Every Sculk module [loaders] can see, by the marker each published module carries. A module present
     * twice at different versions, shaded and loaded, is listed once per version.
     */
    public fun visibleModules(loaders: Collection<ClassLoader>, modules: Collection<String>): List<ModuleCopy> = modules.flatMap { module ->
        loaders.distinct().flatMap { loader ->
            try {
                loader.getResources("$MARKERS$module.properties").toList().mapNotNull { url ->
                    // Uncached, so reading a marker never keeps another plugin's jar open.
                    url.openConnection().apply { useCaches = false }.getInputStream().use(::versionOf)
                }
            } catch (_: IOException) {
                emptyList()
            }
        }.distinct().map { ModuleCopy(module, it) }
    }

    private fun versionOf(input: InputStream): String? = Properties().apply { load(input) }.getProperty("version")

    /** Jars in [folder] whose declared plugin is not among [loaded], matched without case. */
    public fun unloadedPlugins(folder: Path, loaded: Collection<String>): List<UnloadedPlugin> {
        if (!Files.isDirectory(folder)) return emptyList()
        val names = loaded.map(String::lowercase).toSet()
        val jars = try {
            Files.list(folder).use { stream -> stream.filter { it.isRegularFile() && it.extension == "jar" }.toList() }
        } catch (_: IOException) {
            return emptyList()
        }
        return jars.sortedBy { it.name }.mapNotNull { jar ->
            val metadata = contents(jar).metadata
            val name = declaredName(metadata)
            if (name != null && name.lowercase() in names) {
                null
            } else {
                UnloadedPlugin(jar.name, name, declaredLibraries(metadata).size)
            }
        }
    }

    /**
     * Lines of the server log [log] that are about [plugin] and name deprecated, experimental or legacy
     * API, a Maven Central download or an api-version. Lines the plugin logged itself, the Doctor's own
     * multi-line summary included, are left out. Reads
     * at most the first eight MiB: the server's startup warnings come first.
     */
    public fun loggedWarnings(log: Path, plugin: String): List<String> {
        if (!log.isRegularFile()) return emptyList()
        val text = try {
            Files.newInputStream(log).use { it.readNBytes(LOG_LIMIT.toInt()) }.toString(Charsets.UTF_8)
        } catch (_: IOException) {
            return emptyList()
        }
        val mention = Regex("""(?<![\w-])${Regex.escape(plugin)}(?![\w-])""")
        return text.lineSequence()
            .filter {
                mention.containsMatchIn(it) && WARNING_WORDS.containsMatchIn(it) && "[$plugin]" !in it &&
                    !DOCTOR_OUTPUT.containsMatchIn(it)
            }
            .map { it.trim() }
            .distinct()
            .toList()
    }
}

/** Whether the Sculk and Kotlin this code runs with keep their own packages, or were relocated when shaded. */
@SculkInternal
public object OwnRuntimes {
    // Joined at run time: relocation rewrites string constants that look like the relocated packages.
    private val SCULK_PACKAGE = listOf("studio", "sculk", "").joinToString(".")
    private val KOTLIN_PACKAGE = listOf("kotlin", "").joinToString(".")

    public val sculkUnrelocated: Boolean get() = OwnRuntimes::class.java.name.startsWith(SCULK_PACKAGE)

    public val kotlinUnrelocated: Boolean get() = KotlinVersion::class.java.name.startsWith(KOTLIN_PACKAGE)
}
