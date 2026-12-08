package studio.sculk.resourcepack.model

import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.IOException
import javax.imageio.ImageIO

/**
 * A named glyph a plugin draws in text with `<glyph:name>`: the whole image [texture] (`namespace:path.png`
 * under `textures/`) as one character of a bitmap font, [height] pixels tall and [ascent] above the baseline.
 * The builder assigns its character and measures its advance from the image as the client does.
 */
@SculkExperimental
public class GlyphSpec(
    public val name: String,
    public val texture: ResourceId,
    public val ascent: Int,
    public val height: Int = DEFAULT_HEIGHT,
) {
    init {
        require(NAME.matches(name)) { "A glyph name is 1 to 64 of a-z, 0-9, '_', '-', not '$name'." }
        require(texture.path.endsWith(".png")) { "A glyph texture is a PNG path with its extension, not '$texture'." }
        require(height in 1..MAX_HEIGHT && ascent <= height) {
            "A glyph is 1 to $MAX_HEIGHT pixels tall with an ascent at most its height."
        }
    }

    override fun toString(): String = "GlyphSpec($name, $texture)"

    @SculkExperimental
    public companion object {
        private val NAME = Regex("[a-z0-9_-]{1,64}")
        private const val DEFAULT_HEIGHT = 8
        private const val MAX_HEIGHT = 256
    }
}

/** A glyph as built: the [font] it is drawn in, the [character] that draws it and its [advance] in pixels. */
@SculkExperimental
public class GlyphEntry(public val name: String, public val font: ResourceId, public val character: String, public val advance: Int) {
    override fun equals(other: Any?): Boolean =
        other is GlyphEntry && other.name == name && other.font == font && other.character == character && other.advance == advance

    override fun hashCode(): Int = listOf(name, font, character, advance).hashCode()

    override fun toString(): String = "GlyphEntry($name, $font, U+%04X, $advance)".format(character.codePointAt(0))
}

/**
 * The glyphs a pack draws, written beside the pack (`<name>.glyphs.json` in the plugin jar) so the server can
 * resolve `<glyph:name>` and measure it without the pack: the [shiftFont] for `<shift:N>` when the pack holds
 * it, and each glyph's font, character and advance.
 */
@SculkExperimental
public class GlyphManifest(glyphs: List<GlyphEntry>, public val shiftFont: ResourceId? = null) {
    /** The glyphs, sorted by name. */
    public val glyphs: List<GlyphEntry> = glyphs.sortedBy { it.name }

    init {
        val duplicate = this.glyphs.groupBy { it.name }.filterValues { it.size > 1 }.keys
        require(duplicate.isEmpty()) { "Glyph names are unique, but $duplicate repeat." }
    }

    /** The manifest as JSON. */
    public fun toJsonValue(): JsonObject = JsonObject.of(
        "shift_font" to shiftFont?.toString()?.json(),
        "glyphs" to JsonObject(
            glyphs.associate {
                it.name to JsonObject.of("font" to it.font.toString().json(), "char" to it.character.json(), "advance" to it.advance.json())
            },
        ),
    )

    @SculkExperimental
    public companion object {
        /** The manifest in [json]; fails with [SculkFailure.InvalidInput] when it is not one. */
        public fun parse(json: String): SculkResult<GlyphManifest> {
            val root = when (val parsed = JsonValue.parse(json, "glyph manifest")) {
                is SculkResult.Success -> parsed.value as? JsonObject
                is SculkFailure -> return parsed
            } ?: return invalid("an object")
            val shift = when (val value = root["shift_font"]) {
                null -> null
                is JsonString -> (ResourceId.parse(value.value) as? SculkResult.Success)?.value ?: return invalid("a shift_font id")
                else -> return invalid("a shift_font string")
            }
            val glyphs = (root["glyphs"] as? JsonObject ?: return invalid("a glyphs object")).entries.map { (name, value) ->
                val entry = value as? JsonObject ?: return invalid("glyph '$name' as an object")
                val font = (entry["font"] as? JsonString)?.let { ResourceId.parse(it.value) as? SculkResult.Success }?.value
                val character = (entry["char"] as? JsonString)?.value?.takeIf { it.codePointCount(0, it.length) == 1 }
                val advance = (entry["advance"] as? JsonNumber)?.value as? Long
                if (font == null || character == null || advance == null || advance !in -MAX_ADVANCE..MAX_ADVANCE) {
                    return invalid("glyph '$name' with a font, one char and an advance")
                }
                GlyphEntry(name, font, character, advance.toInt())
            }
            return try {
                SculkResult.success(GlyphManifest(glyphs, shift))
            } catch (repeated: IllegalArgumentException) {
                invalid(repeated.message ?: "unique names")
            }
        }

        private const val MAX_ADVANCE = 4096L

        private fun invalid(expected: String): SculkFailure.InvalidInput =
            SculkFailure.InvalidInput("glyph manifest", expected, "something else")
    }
}

/**
 * The shift font `<shift:N>` draws with: a space provider with a character for every power of two from 1 to
 * 1024 pixels, backwards from U+F801 and forwards from U+F821, so any shift from -2047 to 2047 is a few
 * characters. `sculk-text` writes the same characters; every plugin's copy is byte-identical, so packs merge.
 */
@SculkExperimental
public object ShiftFont {
    /** The font's id. */
    public val ID: ResourceId = ResourceId.of("sculk", "shift")

    /** The first character of the backward shifts; U+F801 + i moves back 2^i pixels. */
    public const val FIRST_BACKWARD: Int = 0xF801

    /** The first character of the forward shifts; U+F821 + i moves forward 2^i pixels. */
    public const val FIRST_FORWARD: Int = 0xF821

    /** How many powers of two each direction has: 2^0 to 2^10. */
    public const val POWERS: Int = 11

    /** The font definition to write at [ID]: one space provider holding every shift character. */
    public fun font(): Font = Font(
        listOf(
            FontProvider.Space(
                (0 until POWERS).flatMap { power ->
                    listOf(FIRST_BACKWARD + power to -(1 shl power).toDouble(), FIRST_FORWARD + power to (1 shl power).toDouble())
                }.toMap(),
            ),
        ),
    )
}

/** PNG checks that read only the header, so a huge image is refused before anything decodes it. */
internal object Png {
    private val SIGNATURE = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0d, 0x0a, 0x1a, 0x0a)
    private const val IHDR_END = 24
    private const val WIDTH_AT = 16
    private const val HEIGHT_AT = 20
    const val MAX_SIDE: Int = 8192

    fun isPng(bytes: ByteArray): Boolean = bytes.size >= SIGNATURE.size && bytes.copyOf(SIGNATURE.size).contentEquals(SIGNATURE)

    /** Width and height from the IHDR chunk, or null when the bytes are not a PNG. */
    fun size(bytes: ByteArray): Pair<Int, Int>? {
        if (!isPng(bytes) || bytes.size < IHDR_END || String(bytes, 12, 4, Charsets.US_ASCII) != "IHDR") return null
        return int(bytes, WIDTH_AT) to int(bytes, HEIGHT_AT)
    }

    private fun int(bytes: ByteArray, at: Int): Int =
        (0 until 4).fold(0) { value, index -> (value shl 8) or (bytes[at + index].toInt() and 0xFF) }

    /**
     * The advance of [bytes] drawn as one bitmap cell [height] pixels tall, as the client computes it: the last
     * inked column plus one, scaled and rounded, plus one pixel of spacing. Null when it is not a PNG of at
     * most [MAX_SIDE] pixels a side.
     */
    fun advance(bytes: ByteArray, height: Int): Int? {
        val (width, tall) = size(bytes) ?: return null
        if (width !in 1..MAX_SIDE || tall !in 1..MAX_SIDE) return null
        val image = try {
            ImageIO.read(ByteArrayInputStream(bytes))
        } catch (broken: IOException) {
            null
        } ?: return null
        val inked = inkedWidth(image)
        return (0.5 + (inked * (height.toFloat() / image.height)).toDouble()).toInt() + 1
    }

    // Alpha decides where there is one, luminance in grey images; an opaque colour image is inked everywhere.
    private fun inkedWidth(image: BufferedImage): Int {
        for (column in image.width - 1 downTo 0) {
            for (row in 0 until image.height) {
                val inked = when {
                    image.colorModel.hasAlpha() -> (image.getRGB(column, row) ushr ALPHA_SHIFT) and BYTE != 0
                    image.raster.numBands == 1 -> image.raster.getSample(column, row, 0) != 0
                    else -> true
                }
                if (inked) return column + 1
            }
        }
        return 0
    }

    private const val ALPHA_SHIFT = 24
    private const val BYTE = 0xFF
}
