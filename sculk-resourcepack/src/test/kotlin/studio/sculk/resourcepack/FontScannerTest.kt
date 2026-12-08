package studio.sculk.resourcepack

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.getOrThrow
import studio.sculk.text.GlyphWidths
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class FontScannerTest {
    private val inked = 0xFF000000.toInt()

    // Two 8x8 cells: the first inked in columns 0 to 4, the second empty.
    private val icons = png(16, 8) { x, _ -> x < 5 }

    // One 8x8 cell inked in columns 0 to 2, drawn 16 pixels high.
    private val tall = png(8, 8) { x, _ -> x < 3 }

    private val pack = PackFiles.of(
        mapOf(
            "assets/minecraft/font/default.json" to """
                {"providers": [
                  {"type": "bitmap", "file": "sculk:font/icons.png", "ascent": 7, "chars": [""]},
                  {"type": "minecraft:bitmap", "file": "sculk:font/tall.png", "height": 16, "ascent": 12, "chars": [""]},
                  {"type": "space", "advances": {" ": 4, "": -1, "": 2.5, "": 30}},
                  {"type": "reference", "id": "sculk:extra"},
                  {"type": "ttf", "file": "sculk:fancy.ttf", "size": 11, "oversample": 2}
                ]}
            """.trimIndent().toByteArray(),
            "assets/sculk/font/extra.json" to """{"providers": [{"type": "space", "advances": {"": -8}}]}""".toByteArray(),
            "assets/sculk/textures/font/icons.png" to icons,
            "assets/sculk/textures/font/tall.png" to tall,
        ),
    )

    @Test
    fun `a bitmap glyph advances one past its last inked column, plus spacing`() {
        val scan = FontScanner.scan(pack).getOrThrow()
        assertEquals(6, scan.advances[0xE000])
        assertEquals(1, scan.advances[0xE001], "an empty cell")
    }

    @Test
    fun `a taller bitmap scales its inked width before rounding`() {
        assertEquals(7, FontScanner.scan(pack).getOrThrow().advances[0xE002])
    }

    @Test
    fun `space advances keep their sign and the first provider wins`() {
        val advances = FontScanner.scan(pack).getOrThrow().advances
        assertEquals(4, advances[' '.code])
        assertEquals(-1, advances[0xF801])
        assertEquals(3, advances[0xF802])
        assertEquals(6, advances[0xE000], "the bitmap came first")
        assertEquals(-8, advances[0xF803], "through the reference")
    }

    @Test
    fun `a ttf provider is skipped with a note`() {
        val scan = FontScanner.scan(pack).getOrThrow()
        assertEquals(1, scan.notes.size)
        assertTrue(scan.notes.single().contains("ttf"))
    }

    @Test
    fun `the scan feeds width, centre and wrap with the vanilla table underneath`() {
        val font = FontScanner.scan(pack).getOrThrow().glyphWidths()
        assertEquals(12, font.width(""))
        assertEquals(5, font.width(""), "negative space pulls the next glyph back")
        assertEquals(GlyphWidths.DEFAULT.width("Hi"), font.width("Hi"))
        assertEquals(listOf("", ""), font.wrap("", maxWidth = 12))
    }

    @Test
    fun `a missing font or bitmap fails as invalid input`() {
        assertInstanceOf(SculkFailure.InvalidInput::class.java, FontScanner.scan(pack, "sculk:missing"))
        val broken = pack.with(
            "assets/sculk/font/bad.json",
            """{"providers": [{"type": "bitmap", "file": "sculk:none.png", "chars": ["a"]}]}""".toByteArray(),
        )
        assertInstanceOf(SculkFailure.InvalidInput::class.java, FontScanner.scan(broken, "sculk:bad"))
        val cycle = pack.with("assets/sculk/font/loop.json", """{"providers": [{"type": "reference", "id": "sculk:loop"}]}""".toByteArray())
        assertInstanceOf(SculkFailure.InvalidInput::class.java, FontScanner.scan(cycle, "sculk:loop"))
    }

    private fun png(width: Int, height: Int, ink: (Int, Int) -> Boolean): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        for (x in 0 until width) for (y in 0 until height) if (ink(x, y)) image.setRGB(x, y, inked)
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }
}
