package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import java.util.zip.ZipFile

/** Fails when [archive] does not carry [licence], word for word and once, at [entry]. */
@CacheableTask
abstract class VerifyJarLicence : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val archive: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val licence: RegularFileProperty

    @get:Input
    abstract val entry: Property<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val jar = archive.get().asFile
        val texts = ZipFile(jar).use { zip ->
            zip.entries().asSequence().filter { it.name == entry.get() }.map { zip.getInputStream(it).readBytes().decodeToString() }.toList()
        }
        if (texts != listOf(licence.get().asFile.readText())) {
            throw GradleException("${jar.name} must carry the repository's LICENSE once, at ${entry.get()}; it has ${texts.size} files there.")
        }
        report.get().asFile.writeText("ok: ${entry.get()}\n")
    }
}
