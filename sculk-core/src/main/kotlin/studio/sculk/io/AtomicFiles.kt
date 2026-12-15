package studio.sculk.io

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.name

/**
 * Files replaced whole, so a crash, a full disk or a reader at the same moment sees the old contents or
 * the new, never a mix: what Sculk writes its own configuration and data files with.
 */
@SculkExperimental
public object AtomicFiles {
    /**
     * Replaces [path] with [bytes], creating it and its folders when missing. The new contents reach the
     * disk in a temporary file beside it, which then takes its place in one step; only a file no rename can
     * replace, such as a single-file bind mount, is rewritten in place without that guarantee.
     *
     * Where the file system has POSIX permissions, [ownerOnly] makes the file readable and writable by its
     * owner alone, for files that hold secrets, and its contents are never readable by more while they are
     * written. Otherwise an existing file keeps its permissions and a new one takes the defaults.
     *
     * Blocking; call it off a tick thread. Returns [path], or [SculkFailure.OperationFailed] when the file
     * cannot be written, which leaves an existing file as it was.
     */
    public fun replace(path: Path, bytes: ByteArray, ownerOnly: Boolean = false): SculkResult<Path> = try {
        if (ownerOnly) DurableFiles.replace(path, bytes, DurableFiles.OWNER_ONLY) else DurableFiles.replace(path, bytes)
        SculkResult.success(path)
    } catch (failure: IOException) {
        val folder = path.toAbsolutePath().parent
        SculkFailure.OperationFailed("write ${path.name}", failure, "Check that the server can write to $folder.")
    }

    /** Replaces [path] with [text] in UTF-8, as the [ByteArray] overload does. */
    public fun replace(path: Path, text: String, ownerOnly: Boolean = false): SculkResult<Path> =
        replace(path, text.toByteArray(Charsets.UTF_8), ownerOnly)
}
