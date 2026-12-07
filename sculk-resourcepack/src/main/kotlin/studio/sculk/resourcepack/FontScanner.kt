package studio.sculk.resourcepack

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.runtime.SculkLog
import studio.sculk.text.GlyphWidths
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.IOException
import javax.imageio.ImageIO
import kotlin.math.roundToInt

/**
 * The advances a font in a pack gives its glyphs: what [GlyphWidths] needs so that `width`, `centre`
 * and `wrap` stay right with custom fonts. [notes] lists what the scan could not measure.
 */
@SculkExperimental
public class FontScan(public val font: String, public val advances: Map<Int, Int>, public val notes: List<String>) {
    /** [base] with this font's advances on top: for the default font, the vanilla table and the pack's glyphs. */
    public fun glyphWidths(base: GlyphWidths = GlyphWidths.DEFAULT): GlyphWidths = base.withAdvances(advances)

    override fun toString(): String = "FontScan($font, ${advances.size} glyphs, ${notes.size} notes)"
}

/**
 * Reads glyph advances from a pack's font definitions, `assets/<namespace>/font/<name>.json`, as the
 * client computes them:
 *
 * - `bitmap`: each cell's advance is its last column with any opaque pixel, plus one, scaled by
 *   `height / cell height` and rounded, plus one pixel of spacing; an empty cell advances one pixel.
 *   `\u0000` in `chars` marks an unused cell.
 * - `space`: the advance given, negative included, rounded to whole pixels.
 * - `reference`: the referenced font's providers, in place.
 * - `ttf`, `unihex` and `legacy_unicode` need a rasteriser or a vanilla asset, so their glyphs are
 *   skipped with a note and measure the base table's width.
 *
 * Where two providers define a code point, the first wins, as in the client. Scans read only the pack
 * given; a font split across several packs is scanned pack by pack, the highest priority last into
 * [GlyphWidths.withAdvances].
 */
@SculkExperimental
public object FontScanner {
    private const val DEFAULT_HEIGHT = 8
    private const val MAX_IMAGE_SIDE = 8192
    private const val MAX_REFERENCE_DEPTH = 16
    private const val OPAQUE_ALPHA = 0
    private const val ALPHA_SHIFT = 24
    private const val BYTE = 0xFF

    /**
     * Scans [font] (`namespace:name`, `minecraft:default` by default) in [pack]. Fails with
     * [SculkFailure.InvalidInput] when the font file is missing or malformed, or a bitmap it names is
     * missing, not a PNG, larger than 8192 pixels a side, or not divisible into its cells. Every
     * provider skipped is a note, logged to [log] when given.
     */
    public fun scan(pack: PackFiles, font: String = "minecraft:default", log: SculkLog? = null): SculkResult<FontScan> {
        val advances = LinkedHashMap<Int, Int>()
        val notes = ArrayList<String>()
        val failure = scanFont(pack, font, advances, notes, HashSet(), 0)
        if (failure != null) return failure
        notes.forEach { log?.info(it) }
        return SculkResult.success(FontScan(font, advances.toMap(), notes.toList()))
    }

    private fun scanFont(
        pack: PackFiles,
        font: String,
        advances: MutableMap<Int, Int>,
        notes: MutableList<String>,
        visiting: MutableSet<String>,
        depth: Int,
    ): SculkFailure? {
        val path = assetPath(font, "font", ".json")
        if (!visiting.add(font) || depth > MAX_REFERENCE_DEPTH) return invalid(path, "a font that does not reference itself", "a cycle")
        val bytes = pack.read(path) ?: return invalid(path, "a font definition", "no such file")
        val providers = try {
            JsonParser.parseString(String(bytes, Charsets.UTF_8)).objectOrNull()?.get("providers")?.takeIf { it.isJsonArray }?.asJsonArray
        } catch (malformed: JsonParseException) {
            return invalid(path, "JSON", malformed.message ?: "malformed JSON")
        } ?: return invalid(path, "an object with a providers array", "something else")
        for ((index, element) in providers.withIndex()) {
            val provider = element.objectOrNull() ?: return invalid(path, "provider $index as an object", element.toString())
            val failure = when (val type = provider.string("type")?.removePrefix("minecraft:")) {
                "bitmap" -> bitmap(pack, path, provider, advances)

                "space" -> space(path, provider, advances)

                "reference" -> {
                    val id = provider.string("id") ?: return invalid(path, "a reference with an id", provider.toString())
                    scanFont(pack, id, advances, notes, visiting, depth + 1)
                }

                "ttf", "unihex", "legacy_unicode" -> {
                    notes += "$path provider $index ($type) is not measured; its glyphs use the base table's widths."
                    null
                }

                else -> {
                    notes += "$path provider $index has unknown type '$type' and was skipped."
                    null
                }
            }
            if (failure != null) return failure
        }
        visiting.remove(font)
        return null
    }

    private fun bitmap(pack: PackFiles, fontPath: String, provider: JsonObject, advances: MutableMap<Int, Int>): SculkFailure? {
        val file = provider.string("file") ?: return invalid(fontPath, "a bitmap provider with a file", provider.toString())
        val rows =
            provider.get("chars")?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { it.takeIf { row -> row.isJsonPrimitive }?.asString }
                ?: return invalid(fontPath, "a bitmap provider with chars", provider.toString())
        val height = provider.get("height")?.takeIf { it.isJsonPrimitive }?.asInt ?: DEFAULT_HEIGHT
        val texturePath = assetPath(file, "textures", "")
        val image = readImage(pack, texturePath) ?: return invalid(texturePath, "a PNG of at most $MAX_IMAGE_SIDE pixels a side", "none")
        val grid = rows.map { it.codePoints().toArray() }
        val columns = grid.firstOrNull()?.size ?: 0
        if (columns == 0 ||
            grid.any { it.size != columns }
        ) {
            return invalid(fontPath, "chars rows of equal, non-zero length", rows.toString())
        }
        if (image.width % columns != 0 || image.height % grid.size != 0) {
            return invalid(texturePath, "a size divisible into ${grid.size} rows of $columns cells", "${image.width}x${image.height}")
        }
        val cellWidth = image.width / columns
        val cellHeight = image.height / grid.size
        val scale = height.toFloat() / cellHeight
        grid.forEachIndexed { row, codePoints ->
            codePoints.forEachIndexed { column, codePoint ->
                if (codePoint != 0 && codePoint !in advances) {
                    val inked = inkedWidth(image, column * cellWidth, row * cellHeight, cellWidth, cellHeight)
                    // As the client rounds it: (int) (0.5 + width * scale) + 1.
                    advances[codePoint] = (0.5 + (inked * scale).toDouble()).toInt() + 1
                }
            }
        }
        return null
    }

    private fun space(fontPath: String, provider: JsonObject, advances: MutableMap<Int, Int>): SculkFailure? {
        val entries =
            provider.get("advances")?.objectOrNull() ?: return invalid(fontPath, "a space provider with advances", provider.toString())
        for ((key, value) in entries.entrySet()) {
            val codePoints = key.codePoints().toArray()
            if (codePoints.size != 1) return invalid(fontPath, "one character per space advance", "'$key'")
            val advance = value.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asFloat
                ?: return invalid(fontPath, "a number for '$key'", value.toString())
            if (codePoints[0] !in advances) advances[codePoints[0]] = advance.roundToInt()
        }
        return null
    }

    // One past the last column with a pixel the client counts as inked, or 0 for an empty cell.
    private fun inkedWidth(image: BufferedImage, x0: Int, y0: Int, width: Int, height: Int): Int {
        for (column in width - 1 downTo 0) {
            for (row in 0 until height) {
                if (inked(image, x0 + column, y0 + row)) return column + 1
            }
        }
        return 0
    }

    // The client reads alpha from images with an alpha channel and luminance from grey ones; an
    // opaque colour image is inked everywhere.
    private fun inked(image: BufferedImage, x: Int, y: Int): Boolean = when {
        image.colorModel.hasAlpha() -> (image.getRGB(x, y) ushr ALPHA_SHIFT) and BYTE != OPAQUE_ALPHA
        image.raster.numBands == 1 -> image.raster.getSample(x, y, 0) != 0
        else -> true
    }

    private fun readImage(pack: PackFiles, path: String): BufferedImage? {
        val bytes = pack.read(path) ?: return null
        return try {
            ImageIO.read(ByteArrayInputStream(bytes))?.takeIf { it.width in 1..MAX_IMAGE_SIDE && it.height in 1..MAX_IMAGE_SIDE }
        } catch (broken: IOException) {
            null
        }
    }

    private fun assetPath(id: String, kind: String, extension: String): String {
        val namespace = if (':' in id) id.substringBefore(':') else "minecraft"
        return "assets/$namespace/$kind/${id.substringAfter(':')}$extension"
    }

    private fun invalid(location: String, expected: String, received: String): SculkFailure.InvalidInput =
        SculkFailure.InvalidInput(location, expected, received.take(MAX_SHOWN))

    private fun JsonElement.objectOrNull(): JsonObject? = if (isJsonObject) asJsonObject else null

    private fun JsonObject.string(key: String): String? = get(key)?.takeIf { it.isJsonPrimitive }?.asString

    private const val MAX_SHOWN = 120
}
