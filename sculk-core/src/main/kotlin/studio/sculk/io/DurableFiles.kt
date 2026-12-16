package studio.sculk.io

import studio.sculk.annotation.SculkInternal
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import kotlin.io.path.name

/** Files replaced whole, so a crash or a full disk leaves the old contents or the new, never a mix. */
@SculkInternal
public object DurableFiles {
    private val inPlace = Any()

    /** Read and write for the owner alone, for files that hold secrets. */
    public val OWNER_ONLY: Set<PosixFilePermission> = setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)

    /**
     * Replaces [path] with [bytes] durably: the new contents reach the disk in a hidden file of this call's
     * own beside it, `.<name>.<unique>.tmp`, before [move] puts them in its place, so a crash leaves one or
     * the other, and calls replacing one file at once each put their own contents there whole, the last one
     * staying. Only a file no rename can replace, such as a single-file bind mount, is rewritten in place,
     * without the first guarantee; any other failure leaves it untouched. An interrupt, which a cancelled
     * `runInterruptible` sends, ends the call with [path] untouched, and no longer once it is being rewritten.
     *
     * Where the file system has POSIX permissions the new file takes [permissions], by default the old file's;
     * with none it takes the defaults of new files.
     */
    public fun replace(
        path: Path,
        bytes: ByteArray,
        permissions: Set<PosixFilePermission>? = permissionsOf(path),
        move: (from: Path, to: Path) -> Unit = ::moveAtomically,
    ) {
        path.toAbsolutePath().parent?.let(Files::createDirectories)
        val temporary = path.resolveSibling(".${path.name}.${UUID.randomUUID()}.tmp")
        val posix = permissions?.takeIf { "posix" in path.fileSystem.supportedFileAttributeViews() }
        try {
            if (posix != null) {
                // Security boundary: the file may hold secrets, so its contents are never readable by more than they will be.
                Files.createFile(temporary, PosixFilePermissions.asFileAttribute(OWNER_ONLY))
            }
            writeDurably(temporary, bytes)
            posix?.let { Files.setPosixFilePermissions(temporary, it) }
            try {
                move(temporary, path)
            } catch (refused: FileSystemException) {
                if (!cannotRename(refused)) throw refused
                // Two calls writing one file in place would mix their bytes.
                synchronized(inPlace) { rewrite(path, bytes) }
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    /** [path]'s POSIX permissions; null for a missing file and where the file system has none. */
    public fun permissionsOf(path: Path): Set<PosixFilePermission>? = try {
        Files.getPosixFilePermissions(path)
    } catch (_: UnsupportedOperationException) {
        null
    } catch (_: NoSuchFileException) {
        null
    }

    /** Moves [from] over [to] in one step, as [replace] does by default. */
    public fun moveAtomically(from: Path, to: Path) {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    // A single-file bind mount (Docker) is a mount point: renaming onto it fails with EXDEV or EBUSY,
    // which the JDK reports as these two; EBUSY has no subtype, so only its reason tells it apart.
    private fun cannotRename(error: FileSystemException): Boolean {
        if (error is AtomicMoveNotSupportedException) return true
        return error.javaClass == FileSystemException::class.java && error.reason?.contains("busy", ignoreCase = true) == true
    }

    // An interrupt closes a FileChannel half way through a write, so a file with no copy beside it is never written with one.
    private fun rewrite(path: Path, bytes: ByteArray) {
        if (Thread.currentThread().isInterrupted) throw ClosedByInterruptException()
        RandomAccessFile(path.toFile(), "rw").use { file ->
            file.write(bytes)
            file.setLength(bytes.size.toLong())
            file.fd.sync()
        }
    }

    private fun writeDurably(path: Path, bytes: ByteArray) {
        FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE).use { channel ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
            channel.force(true)
        }
    }
}
