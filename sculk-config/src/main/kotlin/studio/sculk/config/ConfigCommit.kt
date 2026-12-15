package studio.sculk.config

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.io.DurableFiles
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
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

    private fun verify() {
        if (path.readIfPresent() != original) throw Conflict()
    }

    private fun install() {
        if (text == original) return
        if (backup != null) {
            // Security boundary: the backup may hold secrets and must keep the file's permissions.
            Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
        }
        ConfigLoader.write(path, text, ownerOnly) { from, to ->
            verify()
            DurableFiles.moveAtomically(from, to)
        }
    }

    companion object {
        fun commit(files: List<ConfigCommit>, refused: (Path, SculkFailure) -> Unit = { _, _ -> }): SculkResult<Unit> {
            for (action in listOf(ConfigCommit::verify, ConfigCommit::install)) {
                for (file in files) {
                    val failure = try {
                        action(file)
                        continue
                    } catch (_: Conflict) {
                        ConfigConflict(file.path.name)
                    } catch (io: IOException) {
                        SculkFailure.OperationFailed("write ${file.path.name}", io)
                    }
                    refused(file.path, failure)
                    return failure
                }
            }
            return SculkResult.ok()
        }
    }
}
