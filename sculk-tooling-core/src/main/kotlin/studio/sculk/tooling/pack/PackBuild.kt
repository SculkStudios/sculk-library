package studio.sculk.tooling.pack

import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import studio.sculk.tooling.doctor.Severity
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.time.LocalDateTime
import java.util.SortedMap
import java.util.TreeMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** How a built pack reaches the plugin jar; `sculk { resourcePack { embedding } }` takes it, so it is stable. */
@SculkStable
public enum class PackEmbedding {
    /** The zip and its SHA-1 go into the jar; the plugin publishes the bytes through a `PackHost` at run time. */
    ZIP,

    /** Only the SHA-1 and the URL the pack is uploaded to go into the jar; the build leaves the zip next to it. */
    HASH_AND_URL,

    /** Nothing goes into the jar; the build only writes the zip and its SHA-1. */
    NONE,
}

/** One problem with a pack source, at [path] relative to the pack root. */
@SculkInternal
public data class PackProblem(val severity: Severity, val path: String, val message: String) {
    override fun toString(): String = "${severity.name.padEnd(7)} $path: $message"
}

/** What a pack build is checked against. */
@SculkInternal
public data class PackSettings(
    /** The oldest format the pack claims. */
    val minFormat: PackFormatNumber,
    /** The newest format the pack claims. */
    val maxFormat: PackFormatNumber,
    /** The largest single file allowed, in bytes. */
    val maxFileBytes: Long = DEFAULT_MAX_FILE_BYTES,
    /** The largest zip allowed, in bytes. */
    val maxPackBytes: Long = CLIENT_MAX_PACK_BYTES,
) {
    @SculkInternal
    public companion object {
        /** 8 MiB: larger textures or sounds are almost always an export mistake. */
        public const val DEFAULT_MAX_FILE_BYTES: Long = 8L * 1024 * 1024

        /** 250 MiB, the largest pack the vanilla client downloads. */
        public const val CLIENT_MAX_PACK_BYTES: Long = 250L * 1024 * 1024
    }
}

/** A built pack: its zip, SHA-1 and the problems found on the way, warnings included. */
@SculkInternal
public class BuiltPack(public val zip: ByteArray, public val sha1: String, public val problems: List<PackProblem>) {
    override fun toString(): String = "BuiltPack($sha1, ${zip.size} bytes, ${problems.size} problems)"
}

/**
 * Builds resource packs reproducibly: the same files give the same bytes and the same SHA-1 on every build.
 * Entries are sorted by path with fixed timestamps, as `sculk-resourcepack`'s `PackFiles.toZip` writes them;
 * deflate output can still differ between zlib builds, so two machines may disagree, one machine never does.
 */
@SculkInternal
public object PackBuild {
    // The earliest time a zip records, as local time so no time zone reaches the bytes.
    private val FIXED_TIME: LocalDateTime = LocalDateTime.of(1980, 1, 1, 0, 0)

    private val IGNORED = setOf(".DS_Store", "Thumbs.db", "desktop.ini")

    /** The regular files under [root] by `/`-separated relative path, sorted; operating-system clutter is skipped. */
    public fun read(root: File): SortedMap<String, ByteArray> {
        val files = TreeMap<String, ByteArray>()
        if (!root.isDirectory) return files
        root.walkTopDown().filter { it.isFile && it.name !in IGNORED }.forEach { file ->
            val path = file.relativeTo(root).invariantSeparatorsPath
            if (!path.startsWith("__MACOSX/")) files[path] = file.readBytes()
        }
        return files
    }

    /** [files] as a zip: sorted entries, fixed timestamps. */
    public fun zip(files: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for (path in files.keys.sorted()) {
                val entry = ZipEntry(path)
                entry.timeLocal = FIXED_TIME
                zip.putNextEntry(entry)
                zip.write(files.getValue(path))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** The lower-case hex SHA-1 of [bytes], the hash a client checks a download against. */
    public fun sha1(bytes: ByteArray): String = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }

    /**
     * Validates [files], adds a `pack.mcmeta` when they have none, and zips them. The zip is built even when
     * there are errors, so a report can say how large it would be; callers fail on any [Severity.ERROR].
     */
    public fun build(files: Map<String, ByteArray>, description: String, settings: PackSettings): BuiltPack {
        val complete = TreeMap(files)
        if ("pack.mcmeta" !in complete) {
            complete["pack.mcmeta"] = PackFormats.mcmeta(description, settings.minFormat, settings.maxFormat).toByteArray()
        }
        val problems = PackValidator.validate(complete, settings).toMutableList()
        val zip = zip(complete)
        if (zip.size > settings.maxPackBytes) {
            problems +=
                PackProblem(Severity.ERROR, "(pack)", "the zip is ${zip.size} bytes; clients refuse more than ${settings.maxPackBytes}")
        }
        return BuiltPack(zip, sha1(zip), problems.sortedWith(compareBy({ -it.severity.ordinal }, { it.path })))
    }

    /** Where the plugin jar carries a built pack's description; `sculk-resourcepack`'s `BundledPack` reads it. */
    public const val JAR_DIRECTORY: String = "META-INF/sculk/resourcepacks/"

    /**
     * The `<name>.properties` file the jar carries, in a fixed order with no timestamp: `name`, `sha1`, `size`,
     * and `file` (the zip beside it) or `url` (where it is uploaded).
     */
    public fun descriptor(name: String, sha1: String, size: Long, file: String?, url: String?): String = buildString {
        append("name=").append(escape(name)).append('\n')
        append("sha1=").append(sha1).append('\n')
        append("size=").append(size).append('\n')
        file?.let { append("file=").append(escape(it)).append('\n') }
        url?.let { append("url=").append(escape(it)).append('\n') }
    }

    private val PACK_NAME = Regex("[a-z0-9_.-]{1,64}")

    /** Whether [name] is a pack name a `PackHost` accepts. */
    public fun isPackName(name: String): Boolean = PACK_NAME.matches(name) && name != "." && name != ".."

    // java.util.Properties reads backslash escapes; the values here are names and URLs, so only these matter.
    private fun escape(value: String): String = buildString {
        value.forEach { char ->
            when {
                char == '\\' -> append("\\\\")
                char == '\n' -> append("\\n")
                char == '\r' -> append("\\r")
                char.code > ASCII_MAX || char < ' ' -> append("\\u%04x".format(char.code))
                else -> append(char)
            }
        }
    }

    private const val ASCII_MAX = 0x7e
}
