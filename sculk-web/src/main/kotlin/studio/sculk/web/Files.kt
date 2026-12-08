package studio.sculk.web

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * A relative path that cannot leave the directory it is resolved against: one to 32 segments, each
 * 1 to 255 characters, none empty, `.` or `..`, none starting with `.` (no dotfiles), ending with `.`
 * or a space (Windows drops both), or holding `/`, `\`, `:`, a control character or any of
 * `<>"|?*`. A [SafePath] exists only if every rule held, which is how [FileRoot] makes traversal
 * impossible by construction.
 */
@SculkExperimental
public class SafePath private constructor(public val segments: List<String>) {
    override fun equals(other: Any?): Boolean = other is SafePath && other.segments == segments

    override fun hashCode(): Int = segments.hashCode()

    override fun toString(): String = segments.joinToString("/")

    @SculkExperimental
    public companion object {
        private const val MAX_SEGMENTS = 32
        private const val MAX_SEGMENT = 255
        private const val FORBIDDEN = "/\\:<>\"|?*"

        /** [path] split on `/`, or null when any segment breaks a rule. */
        public fun parse(path: String): SafePath? = of(path.split('/'))

        /** These [segments], or null when any breaks a rule. */
        public fun of(segments: List<String>): SafePath? {
            if (segments.isEmpty() || segments.size > MAX_SEGMENTS) return null
            return if (segments.all(::isSafe)) SafePath(segments.toList()) else null
        }

        internal fun isSafe(segment: String): Boolean = segment.length in 1..MAX_SEGMENT &&
            !segment.startsWith('.') &&
            !segment.endsWith('.') &&
            !segment.endsWith(' ') &&
            segment.none { it.code < 0x20 || it.code == 0x7F || it in FORBIDDEN }
    }
}

/**
 * A directory whose regular files may be served. [resolve] gives a file only when its real path,
 * after every link is followed, is still inside the directory and names the same segments as the
 * request, differing at most in case; a directory, a missing file, a link to another name, a
 * Windows short name such as `ENV~1` for `.env`, or anything else gives null, so nothing is ever
 * listed and no dotfile is reached.
 */
@SculkExperimental
public class FileRoot private constructor(public val directory: Path) {
    /** The regular file at [path] under this root, or null. Reads the file system; call it off any game thread. */
    public fun resolve(path: SafePath): Path? {
        var candidate = directory
        for (segment in path.segments) candidate = candidate.resolve(segment)
        if (!Files.isRegularFile(candidate)) return null
        val real = try {
            candidate.toRealPath()
        } catch (_: IOException) {
            return null
        }
        return if (contains(directory, path, real) && Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) real else null
    }

    override fun toString(): String = "FileRoot($directory)"

    @SculkExperimental
    public companion object {
        /**
         * Whether [real], a real path, is [requested] below [directory]: every real segment passes
         * [SafePath]'s rules and matches the requested one but for case. A short name or a link
         * resolves to another name, and so to a path the request never named.
         */
        internal fun contains(directory: Path, requested: SafePath, real: Path): Boolean {
            if (!real.startsWith(directory)) return false
            val names = directory.relativize(real).map { it.toString() }
            return names.size == requested.segments.size &&
                names.zip(requested.segments).all { (name, asked) -> SafePath.isSafe(name) && name.equals(asked, ignoreCase = true) }
        }

        /** [directory] as a root, or a failure when it does not exist or is not a directory. */
        public fun of(directory: Path): SculkResult<FileRoot> {
            if (!Files.isDirectory(directory)) {
                return SculkFailure.InvalidInput("file root", "an existing directory", directory.toString())
            }
            return SculkResult.catching("resolve the file root $directory") { FileRoot(directory.toRealPath()) }
        }
    }
}
