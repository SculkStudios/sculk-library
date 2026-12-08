package studio.sculk.tooling.pack

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.tooling.doctor.Severity
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

class PackDeclarationsTest {
    private val heart: ByteArray = ByteArrayOutputStream().also { out ->
        val image = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
        for (x in 0 until 5) for (y in 0 until 8) image.setRGB(x, y, 0xFFFF0000.toInt())
        ImageIO.write(image, "png", out)
    }.toByteArray()

    private val source = mapOf("assets/hud/textures/font/heart.png" to heart)

    @Test
    fun `declared glyphs and the shift font are added to the source with their manifest`() {
        val declared = PackDeclarations.apply(
            source,
            "hud:glyphs",
            listOf(GlyphDeclaration("heart", "hud:font/heart.png", 7)),
            shiftFont = true,
        )
        assertEquals(emptyList<PackProblem>(), declared.problems)
        assertEquals(
            listOf("assets/hud/font/glyphs.json", "assets/hud/textures/font/heart.png", "assets/sculk/font/shift.json"),
            declared.files.keys.sorted(),
        )
        assertEquals(6, declared.glyphs?.glyphs?.single()?.advance)
        val assets = PackAssets.collect(declared.files, declared.glyphs)
        assertEquals(listOf("HEART" to "<glyph:heart>"), assets.glyphTags.map { it.name to it.value })
        assertTrue(PackAssets.kotlinSource("x", "Assets", assets).contains("public const val HEART: String = \"<glyph:heart>\""))
    }

    @Test
    fun `nothing declared leaves the source untouched`() {
        val declared = PackDeclarations.apply(source, "hud:glyphs", emptyList(), shiftFont = false)
        assertEquals(source, declared.files)
        assertNull(declared.glyphs)
    }

    @Test
    fun `a missing glyph texture, a bad name and a clash with a source file are errors, not exceptions`() {
        val missing = PackDeclarations.apply(emptyMap(), "hud:glyphs", listOf(GlyphDeclaration("heart", "hud:font/heart.png", 7)), false)
        val badName = PackDeclarations.apply(source, "hud:glyphs", listOf(GlyphDeclaration("Heart!", "hud:font/heart.png", 7)), false)
        val traversal = PackDeclarations.apply(source, "hud:glyphs", listOf(GlyphDeclaration("heart", "hud:../../x.png", 7)), false)
        val clash = PackDeclarations.apply(source + ("assets/sculk/font/shift.json" to "{}".toByteArray()), "hud:glyphs", emptyList(), true)
        listOf(missing, badName, traversal, clash).forEach { declared ->
            assertEquals(Severity.ERROR, declared.problems.singleOrNull()?.severity, declared.problems.toString())
        }
    }

    @Test
    fun `a declaration survives its task-input encoding`() {
        val declaration = GlyphDeclaration("coin", "hud:font/coin.png", 7, 9)
        assertEquals(declaration, GlyphDeclaration.decode(declaration.encode()))
        assertNull(GlyphDeclaration.decode("coin\tx"))
    }

    @Test
    fun `the validator reports the version rules for the claimed formats`() {
        val pack = mapOf(
            "pack.mcmeta" to PackFormats.mcmeta("x", PackFormatNumber(46), PackFormatNumber(97, 1)).toByteArray(),
            "assets/x/items/a.json" to
                """{"model":{"type":"minecraft:special","model":{"type":"minecraft:bed","texture":"x:y"},"base":"minecraft:item/bed"}}"""
                    .toByteArray(),
        )
        val problems = PackValidator.validate(pack, PackSettings(PackFormatNumber(46), PackFormatNumber(97, 1)))
        assertTrue(problems.any { it.severity == Severity.ERROR && it.message.startsWith("PR001:") }, problems.toString())
    }
}
