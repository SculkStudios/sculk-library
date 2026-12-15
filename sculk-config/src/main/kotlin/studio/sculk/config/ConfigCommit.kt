package studio.sculk.config

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.io.DurableFiles
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.io.path.name
import kotlin.io.path.readText

internal fun Path.readIfPresent(): String? = try {
    readText()
} catch (_: NoSuchFileException) {
    null
}

/** A staged destination, including absence when the file is being generated. */
internal class ConfigCommit(
    val path: Path,
    private val original: String?,
    private val text: String,
    private val ownerOnly: Boolean = false,
    private val backup: Path? = null,
) {
    private class Conflict : IOException()

    private fun verify(expected: String? = original) {
        if (path.readIfPresent() != expected) throw Conflict()
    }

    private fun prepare(temporary: Path) {
        val permissions = DurableFiles.permissionsOf(path) ?: DurableFiles.OWNER_ONLY.takeIf { ownerOnly }
        DurableFiles.replace(temporary, text.toByteArray(), permissions)
        if (backup != null) {
            // Security boundary: the backup may hold secrets and must keep the file's permissions.
            Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
        }
    }

    private fun install(temporary: Path, replace: (Path, Path) -> Unit) {
        verify()
        try {
            replace(temporary, path)
        } catch (failure: FileSystemException) {
            // DurableFiles owns the narrow in-place fallback for a destination such as a bind mount.
            ConfigLoader.write(path, text, ownerOnly) { _, _ ->
                verify()
                throw failure
            }
        }
    }

    private fun restore() {
        if (original == null) {
            verify(text)
            Files.delete(path)
        } else {
            ConfigLoader.write(path, original) { from, to ->
                verify(text)
                DurableFiles.moveAtomically(from, to)
            }
        }
    }

    companion object {
        fun commit(
            files: List<ConfigCommit>,
            replace: (Path, Path) -> Unit = DurableFiles::moveAtomically,
            refused: (Path, SculkFailure) -> Unit = { _, _ -> },
        ): SculkResult<Unit> {
            if (files.isEmpty()) return SculkResult.ok()
            val pending = linkedMapOf<ConfigCommit, Path>()
            val installed = mutableListOf<ConfigCommit>()
            var current = files.first()
            try {
                for (file in files) {
                    current = file
                    file.verify()
                    if (file.text != file.original) pending[file] = file.path.resolveSibling(".${UUID.randomUUID()}.tmp")
                }
                for ((file, temporary) in pending) {
                    current = file
                    file.prepare(temporary)
                }
                for ((file, temporary) in pending) {
                    current = file
                    file.install(temporary, replace)
                    installed += file
                }
                return SculkResult.ok()
            } catch (io: IOException) {
                val failed = mutableListOf<String>()
                for (file in installed.asReversed()) {
                    try {
                        file.restore()
                    } catch (recovery: IOException) {
                        failed += file.path.name
                        io.addSuppressed(recovery)
                    }
                }
                val failure = when {
                    failed.isNotEmpty() -> SculkFailure.OperationFailed(
                        "write ${current.path.name} and restore ${failed.joinToString()}",
                        io,
                        "Recovery failed. Check these files before reloading.",
                    )

                    io is Conflict -> ConfigConflict(current.path.name)

                    else -> SculkFailure.OperationFailed("write ${current.path.name}", io)
                }
                refused(current.path, failure)
                return failure
            } finally {
                pending.values.forEach { temporary ->
                    try {
                        Files.deleteIfExists(temporary)
                    } catch (error: IOException) {
                        System.getLogger(ConfigCommit::class.java.name).log(System.Logger.Level.WARNING, "Cannot remove $temporary", error)
                    }
                }
            }
        }
    }
}
