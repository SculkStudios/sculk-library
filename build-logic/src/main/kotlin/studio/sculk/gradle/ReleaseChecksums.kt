package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.util.zip.ZipFile

/**
 * Writes the SHA-256 of every file in the Central [bundle] as `sha256  path` lines, sorted by path.
 *
 * Signatures and their checksums are left out: a PGP signature carries its signing time, so two
 * signings of the same bytes differ. Snapshot timestamps in file names are folded back to `SNAPSHOT`.
 */
@CacheableTask
abstract class WriteReleaseChecksums : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val bundle: RegularFileProperty

    @get:OutputFile
    abstract val checksums: RegularFileProperty

    @TaskAction
    fun write() {
        val lines = ZipFile(bundle.get().asFile).use { zip ->
            zip.entries().asSequence()
                .filter { !it.isDirectory && ".asc" !in it.name }
                .map { "${zip.getInputStream(it).readBytes().hex("SHA-256")}  ${it.name.replace(SNAPSHOT_STAMP, "-SNAPSHOT")}" }
                .sortedBy { it.substringAfter("  ") }
                .toList()
        }
        checksums.get().asFile.writeText(lines.joinToString("\n", postfix = "\n"))
    }

    private companion object {
        val SNAPSHOT_STAMP = Regex("-\\d{8}\\.\\d{6}-\\d+")
    }
}

/**
 * Fails when [checksums] differ from [reference], the list another build of the same commit wrote in a
 * different directory: a jar, POM, module file or SBOM that is not byte-for-byte reproducible.
 */
abstract class CheckReleaseReproducible : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val checksums: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val reference: RegularFileProperty

    @TaskAction
    fun compare() {
        val ours = read(checksums.get().asFile.readLines())
        val theirs = read(reference.get().asFile.readLines())
        val differences = (ours.keys + theirs.keys).sorted().mapNotNull { path ->
            when {
                path !in theirs -> "only in this build: $path"
                path !in ours -> "only in the reference: $path"
                ours[path] != theirs[path] -> "differs: $path"
                else -> null
            }
        }
        if (differences.isNotEmpty()) {
            throw GradleException("The release is not reproducible:\n" + differences.joinToString("\n") { "  $it" })
        }
        logger.lifecycle("Reproducible: ${ours.size} files match ${reference.get().asFile}")
    }

    private fun read(lines: List<String>): Map<String, String> =
        lines.filter(String::isNotBlank).associate { it.substringAfter("  ") to it.substringBefore("  ") }
}
