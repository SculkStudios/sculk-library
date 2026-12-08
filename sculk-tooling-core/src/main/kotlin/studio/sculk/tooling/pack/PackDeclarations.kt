package studio.sculk.tooling.pack

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkInternal
import studio.sculk.resourcepack.model.GlyphManifest
import studio.sculk.resourcepack.model.GlyphSpec
import studio.sculk.resourcepack.model.PackBuilder
import studio.sculk.resourcepack.model.PackLimits
import studio.sculk.resourcepack.model.ResourceId
import studio.sculk.tooling.doctor.Severity

/** A glyph the build script declares: [name] for `<glyph:name>`, the bitmap [texture] (`namespace:path.png`), its metrics. */
@SculkInternal
public data class GlyphDeclaration(val name: String, val texture: String, val ascent: Int, val height: Int = DEFAULT_HEIGHT) {
    /** The declaration as one line a Gradle task input holds. */
    public fun encode(): String = listOf(name, texture, ascent, height).joinToString("\t")

    @SculkInternal
    public companion object {
        /** A bitmap glyph's default height. */
        public const val DEFAULT_HEIGHT: Int = 8

        /** The declaration [encode] wrote, or null for anything else. */
        public fun decode(line: String): GlyphDeclaration? {
            val cells = line.split('\t')
            if (cells.size != FIELDS) return null
            return GlyphDeclaration(cells[0], cells[1], cells[2].toIntOrNull() ?: return null, cells[3].toIntOrNull() ?: return null)
        }

        private const val FIELDS = 4
    }
}

/** A pack source with what the build script declared added: the [files], the [glyphs] it draws, and [problems]. */
@SculkInternal
public class DeclaredPack(
    public val files: Map<String, ByteArray>,
    public val glyphs: GlyphManifest?,
    public val problems: List<PackProblem>,
)

/**
 * Adds what `sculk { resourcePack { } }` declares to a pack source, through the pack model's builder: a bitmap
 * font of the declared glyphs (characters from U+E000 in name order, advances measured from their textures)
 * and the shared shift font. A declared file that the source also holds with other content is an error, never
 * a silent overwrite.
 */
@SculkInternal
public object PackDeclarations {
    /** [source] with the glyphs in [glyphFont] and, when [shiftFont], the shift font added. */
    public fun apply(source: Map<String, ByteArray>, glyphFont: String, glyphs: List<GlyphDeclaration>, shiftFont: Boolean): DeclaredPack {
        if (glyphs.isEmpty() && !shiftFont) return DeclaredPack(source, null, emptyList())
        val where = "sculk { resourcePack { glyph } }"
        val problems = ArrayList<PackProblem>()
        val builder = try {
            val font = ResourceId.of(glyphFont)
            PackBuilder(font.namespace, PackLimits(maxFileBytes = Long.MAX_VALUE / 2, maxTotalBytes = Long.MAX_VALUE / 2)).also { builder ->
                builder.glyphFont = font
                if (shiftFont) builder.shiftFont()
                glyphs.forEach { declared ->
                    val spec = GlyphSpec(declared.name, ResourceId.of(declared.texture), declared.ascent, declared.height)
                    val path = "assets/${spec.texture.namespace}/textures/${spec.texture.path}"
                    source[path]?.let { builder.file(path, it) }
                    builder.glyph(spec)
                }
            }
        } catch (invalid: IllegalArgumentException) {
            return DeclaredPack(source, null, listOf(PackProblem(Severity.ERROR, where, invalid.message ?: "invalid")))
        }
        val built = when (val result = builder.build()) {
            is SculkResult.Success -> result.value
            is SculkFailure -> return DeclaredPack(source, null, listOf(PackProblem(Severity.ERROR, where, result.describe())))
        }
        val files = LinkedHashMap(source)
        built.files.forEach { (path, bytes) ->
            val existing = source[path]
            if (existing != null && !existing.contentEquals(bytes)) {
                problems += PackProblem(Severity.ERROR, path, "the source holds this file and $where writes it too; remove one")
            } else {
                files[path] = bytes
            }
        }
        return DeclaredPack(files, built.glyphs, problems)
    }
}
