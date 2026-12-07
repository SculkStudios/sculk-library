package studio.sculk.resourcepack

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.relativeTo

/**
 * The files of a resource pack, by path relative to its root with `/` separators, such as
 * `pack.mcmeta` and `assets/minecraft/font/default.json`. Immutable.
 */
@SculkExperimental
public class PackFiles private constructor(private val files: Map<String, ByteArray>) {
    /** Every path, sorted. */
    public val paths: List<String> get() = files.keys.sorted()

    /** A copy of the file at [path], or null. */
    public fun read(path: String): ByteArray? = files[path]?.copyOf()

    /** These files with [path] set to [bytes]. */
    public fun with(path: String, bytes: ByteArray): PackFiles = PackFiles(files + (requirePath(path) to bytes.copyOf()))

    /**
     * The pack as a zip a client accepts: entries sorted by path, every timestamp fixed, so the same
     * files always give the same bytes and the same SHA-1.
     */
    public fun toZip(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for (path in paths) {
                val entry = ZipEntry(path)
                entry.timeLocal = FIXED_TIME
                zip.putNextEntry(entry)
                zip.write(files.getValue(path))
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    override fun toString(): String = "PackFiles(${files.size} files)"

    @SculkExperimental
    public companion object {
        // The earliest time a zip records, as local time so no time zone reaches the bytes.
        private val FIXED_TIME: LocalDateTime = LocalDateTime.of(1980, 1, 1, 0, 0)
        private const val MAX_ENTRIES = 65_536
        private const val MAX_TOTAL_BYTES = 1L shl 30
        private const val BUFFER = 64 * 1024

        /** The pack made of [files]; a path that is empty, absolute or holds `..` throws [IllegalArgumentException]. */
        public fun of(files: Map<String, ByteArray>): PackFiles = PackFiles(
            files.entries.associate { (path, bytes) ->
                requirePath(path) to
                    bytes.copyOf()
            },
        )

        /**
         * The files in [zip]. Directories are skipped; an entry with an unsafe path, more than 65 536
         * entries, or more than 1 GiB unpacked fails with [SculkFailure.InvalidInput].
         */
        public fun fromZip(zip: ByteArray): SculkResult<PackFiles> {
            val files = HashMap<String, ByteArray>()
            var total = 0L
            try {
                ZipInputStream(ByteArrayInputStream(zip)).use { input ->
                    while (true) {
                        val entry = input.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val path =
                            entry.name.takeIf(::isSafe) ?: return SculkFailure.InvalidInput("pack zip", "safe relative paths", entry.name)
                        if (files.size >= MAX_ENTRIES) return SculkFailure.InvalidInput("pack zip", "at most $MAX_ENTRIES files", "more")
                        // Read in bounded chunks: a declared size is the archive's claim, not a limit.
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(BUFFER)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            total += read
                            if (total > MAX_TOTAL_BYTES) return SculkFailure.InvalidInput("pack zip", "at most 1 GiB unpacked", "more")
                            out.write(buffer, 0, read)
                        }
                        files[path] = out.toByteArray()
                    }
                }
            } catch (broken: IOException) {
                return SculkFailure.InvalidInput("pack zip", "a zip archive", broken.message ?: "unreadable bytes")
            }
            return SculkResult.success(PackFiles(files))
        }

        /** The regular files under [root], an unpacked pack. Reads the file system; call it off every game thread. */
        public fun fromDirectory(root: Path): SculkResult<PackFiles> = SculkResult.catching("read the pack at $root") {
            val files = Files.walk(root).use { walk ->
                walk.filter { it.isRegularFile() }.toList().associate { file ->
                    file.relativeTo(root).joinToString("/") to Files.readAllBytes(file)
                }
            }
            PackFiles(files)
        }

        private fun isSafe(path: String): Boolean =
            path.isNotEmpty() && !path.startsWith('/') && '\\' !in path && path.split('/').none { it.isEmpty() || it == "." || it == ".." }

        private fun requirePath(path: String): String {
            require(isSafe(path)) { "A pack path is relative, with '/' separators and no empty, '.' or '..' segment, not '$path'." }
            return path
        }
    }
}
