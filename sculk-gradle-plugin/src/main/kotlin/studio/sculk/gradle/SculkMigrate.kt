package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.UntrackedTask
import org.gradle.api.tasks.options.Option
import studio.sculk.annotation.SculkStable
import studio.sculk.tooling.migrate.FileMigration
import studio.sculk.tooling.migrate.MigrationReport
import studio.sculk.tooling.migrate.Migrator

/**
 * Rewrites Sculk 5 usages in this project to Sculk 6 where the rewrite is mechanical: artifact coordinates and
 * catalog versions in build files, and imports of classes whose 6 name is known. Everything else it finds is
 * listed for a person. A dry run unless `--apply` is given; the report goes to `build/reports/sculk/migrate.txt`.
 */
@SculkStable
@UntrackedTask(because = "It reads and, with --apply, rewrites the project's own sources.")
public abstract class SculkMigrate : DefaultTask() {
    /** Whether to write the changes. */
    @get:Internal
    @get:Option(option = "apply", description = "Writes the rewrites instead of only reporting them.")
    public abstract val apply: Property<Boolean>

    /** Kotlin and Java sources. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val sources: ConfigurableFileCollection

    /** Build scripts and version catalogs. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val buildFiles: ConfigurableFileCollection

    /** The directory paths in the report are relative to. */
    @get:Internal public abstract val projectDirectory: DirectoryProperty

    /** The Sculk version build files move to. */
    @get:Input public abstract val sculkVersion: Property<String>

    @get:OutputFile public abstract val report: RegularFileProperty

    init {
        apply.convention(false)
    }

    /** Writes a report of what migrating would change, and rewrites the files too when applying is set. */
    @TaskAction
    public fun migrate() {
        val root = projectDirectory.get().asFile
        val version = sculkVersion.get()
        fun relative(file: java.io.File) = file.relativeTo(root).invariantSeparatorsPath
        val results = sources.files.sorted().map { file -> file to Migrator.migrateSource(relative(file), file.readText()) } +
            buildFiles.files.sorted().map { file -> file to Migrator.migrateBuildFile(relative(file), file.readText(), version) }
        val touched = results.filter { (_, result) -> result.changed || result.notes.isNotEmpty() }
        val write = apply.get()
        if (write) touched.filter { it.second.changed }.forEach { (file, result) -> file.writeText(result.rewritten) }
        val text = MigrationReport(touched.map(Pair<java.io.File, FileMigration>::second), write).toText()
        report.get().asFile.apply { parentFile.mkdirs() }.writeText(text)
        logger.lifecycle(text)
    }
}
