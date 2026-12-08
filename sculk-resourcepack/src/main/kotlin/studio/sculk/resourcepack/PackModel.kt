package studio.sculk.resourcepack

import studio.sculk.annotation.SculkExperimental
import studio.sculk.resourcepack.model.BuiltPack
import studio.sculk.resourcepack.model.GlyphManifest
import studio.sculk.resourcepack.model.MergedPack
import studio.sculk.resourcepack.model.PackFinding
import studio.sculk.resourcepack.model.PackFormatNumber
import studio.sculk.resourcepack.model.PackRules
import studio.sculk.text.Glyph
import studio.sculk.text.Glyphs

/** This format in the pack model's terms, for `PackRules` and `PackFormatTable`. */
@SculkExperimental
public fun PackFormat.toModel(): PackFormatNumber = PackFormatNumber(major, minor)

/** [format] from the pack model as a runtime [PackFormat]. */
@SculkExperimental
public fun PackFormat.Companion.of(format: PackFormatNumber): PackFormat = PackFormat(format.major, format.minor)

/** The pack [PackBuilder][studio.sculk.resourcepack.model.PackBuilder] built, with [meta] as its `pack.mcmeta`, ready to zip and host. */
@SculkExperimental
public fun BuiltPack.toPackFiles(meta: PackMeta): PackFiles = PackFiles.of(files + ("pack.mcmeta" to meta.toJson().toByteArray()))

/** The pack [PackMerger][studio.sculk.resourcepack.model.PackMerger] merged, with [meta] as its `pack.mcmeta`. */
@SculkExperimental
public fun MergedPack.toPackFiles(meta: PackMeta): PackFiles = PackFiles.of(files + ("pack.mcmeta" to meta.toJson().toByteArray()))

/** The version rules ([PackRules]) for these files, claimed for [formats]. */
@SculkExperimental
public fun PackFiles.check(formats: PackFormatRange): List<PackFinding> =
    PackRules.check(paths.associateWith { path -> read(path) ?: ByteArray(0) }, formats.min.toModel(), formats.max.toModel())

/** The glyphs a built pack draws, for [studio.sculk.text.Text.withGlyphs]; shifts need the pack's shift font. */
@SculkExperimental
public fun GlyphManifest.toGlyphs(): Glyphs =
    Glyphs.of(glyphs.map { Glyph(it.name, it.font.toString(), it.character, it.advance) }, shiftFont = shiftFont?.toString())
