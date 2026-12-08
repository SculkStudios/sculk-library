package studio.sculk.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SkipWhenEmpty
import org.gradle.api.tasks.TaskAction
import studio.sculk.annotation.SculkStable
import studio.sculk.tooling.doctor.Severity
import studio.sculk.tooling.pack.DeclaredPack
import studio.sculk.tooling.pack.GlyphDeclaration
import studio.sculk.tooling.pack.PackAssets
import studio.sculk.tooling.pack.PackBuild
import studio.sculk.tooling.pack.PackDeclarations
import studio.sculk.tooling.pack.PackEmbedding
import studio.sculk.tooling.pack.PackFormatNumber
import studio.sculk.tooling.pack.PackSettings

/**
 * Builds the plugin's resource pack: validates it, adds a `pack.mcmeta` when it has none, zips it reproducibly,
 * writes its SHA-1, and writes what the jar carries for `sculk-resourcepack`'s `BundledPack`. Fails with every
 * error at once; warnings are logged and kept in the report.
 */
@SculkStable
@CacheableTask
public abstract class BuildSculkResourcePack : DefaultTask() {
    /** The files of the unpacked pack. */
    @get:InputFiles
    @get:SkipWhenEmpty
    @get:IgnoreEmptyDirectories
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val sourceFiles: ConfigurableFileCollection

    /** The directory [sourceFiles] lie in, which paths in the pack are relative to. */
    @get:Internal
    public abstract val sourceRoot: DirectoryProperty

    @get:Input public abstract val packName: Property<String>

    @get:Input public abstract val packDescription: Property<String>

    @get:Input public abstract val minFormat: Property<String>

    @get:Input public abstract val maxFormat: Property<String>

    @get:Input public abstract val maxFileSize: Property<Long>

    @get:Input public abstract val embedding: Property<PackEmbedding>

    @get:Input @get:Optional
    public abstract val url: Property<String>

    /** Encoded glyph declarations (`ResourcePackSpec.glyph`). */
    @get:Input public abstract val glyphs: ListProperty<String>

    @get:Input public abstract val glyphFont: Property<String>

    @get:Input public abstract val shiftFont: Property<Boolean>

    /** The pack zip. */
    @get:OutputFile public abstract val zipFile: RegularFileProperty

    /** The zip's SHA-1, forty hex digits and a newline. */
    @get:OutputFile public abstract val sha1File: RegularFileProperty

    /** Every problem found, warnings included. */
    @get:OutputFile public abstract val report: RegularFileProperty

    /** The files the plugin jar carries under `META-INF/sculk/resourcepacks/`. */
    @get:OutputDirectory public abstract val jarResources: DirectoryProperty

    /**
     * Builds the pack and writes its zip, SHA-1, report and jar resources; fails the build on an invalid
     * setting or an error in the pack.
     */
    @TaskAction
    public fun build() {
        val name = packName.get()
        if (!PackBuild.isPackName(name)) {
            throw GradleException("sculk { resourcePack { packName } } is 1 to 64 of a-z, 0-9, '_', '-', '.', not '$name'.")
        }
        val settings = try {
            PackSettings(PackFormatNumber.parse(minFormat.get()), PackFormatNumber.parse(maxFormat.get()), maxFileSize.get())
        } catch (invalid: IllegalArgumentException) {
            throw GradleException("sculk { resourcePack { minFormat / maxFormat } }: ${invalid.message}", invalid)
        }
        if (settings.minFormat > settings.maxFormat) {
            throw GradleException("sculk { resourcePack }: minFormat ${settings.minFormat} is newer than maxFormat ${settings.maxFormat}.")
        }
        val declared = declaredPack(PackBuild.read(sourceRoot.get().asFile), glyphFont.get(), glyphs.get(), shiftFont.get())
        val built = PackBuild.build(declared.files, packDescription.get(), settings)
        val problems = declared.problems + built.problems
        val text = buildString {
            append(
                "Sculk resource pack '$name': ${built.zip.size} bytes, SHA-1 ${built.sha1}, formats ${settings.minFormat} to ${settings.maxFormat}\n",
            )
            problems.forEach { append("  $it\n") }
            if (problems.isEmpty()) append("  no problems\n")
        }
        report.get().asFile.apply { parentFile.mkdirs() }.writeText(text)
        if (problems.any { it.severity == Severity.ERROR }) throw GradleException(text)
        if (problems.isNotEmpty()) logger.warn(text) else logger.info(text)

        zipFile.get().asFile.apply { parentFile.mkdirs() }.writeBytes(built.zip)
        sha1File.get().asFile.apply { parentFile.mkdirs() }.writeText(built.sha1 + "\n")
        val directory = jarResources.get().asFile
        directory.deleteRecursively()
        val packs = directory.resolve(PackBuild.JAR_DIRECTORY).apply { mkdirs() }
        when (embedding.get()) {
            PackEmbedding.ZIP -> {
                packs.resolve("$name.zip").writeBytes(built.zip)
                packs.resolve(
                    "$name.properties",
                ).writeText(PackBuild.descriptor(name, built.sha1, built.zip.size.toLong(), "$name.zip", null))
            }

            PackEmbedding.HASH_AND_URL -> {
                val at = url.orNull?.replace("{sha1}", built.sha1)
                    ?: throw GradleException("sculk { resourcePack { url } } is required with PackEmbedding.HASH_AND_URL.")
                if (!at.startsWith("https://") && !at.startsWith("http://")) {
                    throw GradleException("sculk { resourcePack { url } } is an http or https URL, not '$at'.")
                }
                packs.resolve("$name.properties").writeText(PackBuild.descriptor(name, built.sha1, built.zip.size.toLong(), null, at))
            }

            PackEmbedding.NONE -> Unit
        }
        val manifest = declared.glyphs
        if (manifest != null && embedding.get() != PackEmbedding.NONE) {
            packs.resolve("$name.glyphs.json").writeText(manifest.toJsonValue().toJson() + "\n")
        }
    }
}

/** The pack source with the glyphs and shift font the build script declared, or a build failure for a bad declaration. */
internal fun declaredPack(source: Map<String, ByteArray>, glyphFont: String, glyphs: List<String>, shiftFont: Boolean): DeclaredPack {
    val declarations = glyphs.map { line ->
        GlyphDeclaration.decode(line) ?: throw GradleException("sculk { resourcePack { glyph } }: unreadable declaration '$line'.")
    }
    return PackDeclarations.apply(source, glyphFont, declarations, shiftFont)
}

/** Writes typed assets: a Kotlin object of constants for the sounds, fonts, glyphs and item models a pack defines. */
@SculkStable
@CacheableTask
public abstract class GenerateSculkAssets : DefaultTask() {
    /** The files of the unpacked pack. */
    @get:InputFiles
    @get:SkipWhenEmpty
    @get:IgnoreEmptyDirectories
    @get:PathSensitive(PathSensitivity.RELATIVE)
    public abstract val sourceFiles: ConfigurableFileCollection

    /** The directory [sourceFiles] lie in. */
    @get:Internal
    public abstract val sourceRoot: DirectoryProperty

    /** The fully qualified name of the generated object. */
    @get:Input public abstract val assetsClass: Property<String>

    /** Whether to write the object; when false the output stays empty, so nothing stale is compiled. */
    @get:Input public abstract val enabledByAuthor: Property<Boolean>

    /** Encoded glyph declarations (`ResourcePackSpec.glyph`). */
    @get:Input public abstract val glyphs: ListProperty<String>

    @get:Input public abstract val glyphFont: Property<String>

    @get:Input public abstract val shiftFont: Property<Boolean>

    @get:OutputDirectory public abstract val outputDirectory: DirectoryProperty

    /** Replaces the output directory with the generated pack sources. */
    @TaskAction
    public fun generate() {
        val directory = outputDirectory.get().asFile
        directory.deleteRecursively()
        directory.mkdirs()
        if (!enabledByAuthor.get()) return
        val qualified = assetsClass.get()
        val packageName = qualified.substringBeforeLast('.', "")
        val simpleName = qualified.substringAfterLast('.')
        if (!IDENTIFIER.matches(simpleName) || (packageName.isNotEmpty() && !packageName.split('.').all(IDENTIFIER::matches))) {
            throw GradleException("sculk { resourcePack { assetsClass } } is a fully qualified class name, not '$qualified'.")
        }
        val declared = declaredPack(PackBuild.read(sourceRoot.get().asFile), glyphFont.get(), glyphs.get(), shiftFont.get())
        val source = PackAssets.kotlinSource(packageName, simpleName, PackAssets.collect(declared.files, declared.glyphs))
        val file = directory.resolve(packageName.replace('.', '/')).resolve("$simpleName.kt")
        file.parentFile.mkdirs()
        file.writeText(source)
    }

    private companion object {
        val IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]*")
    }
}
