package studio.sculk.resourcepack

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.getOrThrow
import studio.sculk.resourcepack.model.GlyphSpec
import studio.sculk.resourcepack.model.ItemModel
import studio.sculk.resourcepack.model.ItemModelDefinition
import studio.sculk.resourcepack.model.PackBuilder
import studio.sculk.resourcepack.model.PackContribution
import studio.sculk.resourcepack.model.PackFormatTable
import studio.sculk.resourcepack.model.PackMerger
import studio.sculk.resourcepack.model.ResourceId
import studio.sculk.resourcepack.model.ShiftFont
import studio.sculk.text.Glyphs
import studio.sculk.text.Text
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class PackModelTest {
    private fun png(width: Int, height: Int, inked: Int): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        for (x in 0 until inked) for (y in 0 until height) image.setRGB(x, y, 0xFF000000.toInt())
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }

    private val built = PackBuilder("hud")
        .texture(ResourceId.of("hud:font/coin"), png(16, 16, 11))
        .texture(ResourceId.of("hud:font/heart"), png(8, 9, 3))
        .glyph(GlyphSpec("coin", ResourceId.of("hud:font/coin.png"), ascent = 7))
        .glyph(GlyphSpec("heart", ResourceId.of("hud:font/heart.png"), ascent = 8, height = 9))
        .itemModel(ResourceId.of("hud:coin"), ItemModelDefinition(ItemModel.Model(ResourceId.of("hud:item/coin"))))
        .shiftFont()
        .build().getOrThrow()

    private val meta = PackMeta("HUD", PackFormatRange(PackFormat(46), PackFormat(97, 1)))

    @Test
    fun `the builder's glyph advances match what the font scanner measures from the same pack`() {
        val files = built.toPackFiles(meta)
        val scanned = FontScanner.scan(files, "hud:glyphs").getOrThrow().advances
        built.glyphs.glyphs.forEach { glyph -> assertEquals(scanned[glyph.character.codePointAt(0)], glyph.advance, glyph.name) }
    }

    @Test
    fun `the shift font the builder writes measures exactly what sculk-text's shifts claim`() {
        val scanned = FontScanner.scan(built.toPackFiles(meta), ShiftFont.ID.toString()).getOrThrow().glyphWidths()
        val glyphs = built.glyphs.toGlyphs()
        assertEquals(Glyphs.SHIFT_FONT, ShiftFont.ID.toString())
        listOf(-2047, -300, -1, 1, 7, 64, 1500, 2047).forEach { pixels ->
            assertEquals(pixels, scanned.width(glyphs.shift(pixels)), "shift $pixels")
            assertEquals(pixels, glyphs.widths().width(glyphs.shift(pixels)), "shift $pixels")
        }
    }

    @Test
    fun `a built pack renders its glyphs by name through Text`() {
        val glyphs = built.glyphs.toGlyphs()
        val text = Text.DEFAULT.withGlyphs(glyphs)
        assertEquals(glyphs.widths().width(text.render("<glyph:coin>")), built.glyphs.glyphs.first { it.name == "coin" }.advance)
    }

    @Test
    fun `the built pack zips with its pack-mcmeta and passes the version rules`() {
        val files = built.toPackFiles(meta)
        assertTrue("pack.mcmeta" in files.paths)
        assertEquals(emptyList<Any>(), files.check(meta.formats))
        assertEquals(PackFormat(97, 1), PackFormat.of(PackFormatTable.formatOf("26.3")))
        assertEquals(PackFormatTable.formatOf("26.3"), PackFormat(97, 1).toModel())
    }

    @Test
    fun `two plugins' packs merge into one hostable pack and report their conflicts`() {
        val other = PackBuilder(
            "shop",
        ).shiftFont().itemModel(ResourceId.of("hud:coin"), ItemModelDefinition(ItemModel.Empty)).build().getOrThrow()
        val merged = PackMerger.merge(listOf(PackContribution("hud", built.files), PackContribution("shop", other.files)))
        assertEquals(listOf("assets/hud/items/coin.json"), merged.conflicts.map { it.path })
        assertEquals(built.paths.size + 1, merged.toPackFiles(meta).paths.size)
    }
}
