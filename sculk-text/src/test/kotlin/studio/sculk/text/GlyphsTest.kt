@file:OptIn(SculkExperimental::class)

package studio.sculk.text

import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental

class GlyphsTest {
    private val coinChar = String(Character.toChars(0xE000))
    private val coin = Glyph("coin", "hud:glyphs", coinChar, 9)
    private val glyphs = Glyphs.of(listOf(coin))
    private val text = Text.DEFAULT.withGlyphs(glyphs)
    private val plain = PlainTextComponentSerializer.plainText()

    private fun flatten(component: Component): List<Component> = listOf(component) + component.children().flatMap(::flatten)

    private fun codePoints(component: Component): List<Int> = plain.serialize(component).codePoints().toArray().toList()

    @Test
    fun `a glyph tag inserts the glyph's character in its font, never bold`() {
        val rendered = text.render("<bold>Gold <glyph:coin></bold>")
        val glyph = flatten(rendered).filterIsInstance<TextComponent>().single { it.content() == coinChar }
        assertEquals(Key.key("hud:glyphs"), glyph.font())
        assertEquals(
            net.kyori.adventure.text.format.TextDecoration.State.FALSE,
            glyph.decoration(net.kyori.adventure.text.format.TextDecoration.BOLD),
        )
    }

    @Test
    fun `glyphs are added to a custom MiniMessage rather than replacing it`() {
        val star = MiniMessage.builder().editTags { it.tag("star", Tag.selfClosingInserting(Component.text("*"))) }.build()
        val custom = Text(Theme.DEFAULT, star).withGlyphs(glyphs)
        assertEquals("*$coinChar", plain.serialize(custom.render("<star><glyph:coin>")))
    }

    @Test
    fun `a shift is made of the powers of two of its magnitude in the shift font`() {
        assertEquals(listOf(0xF801, 0xF802, 0xF804), codePoints(text.render("<shift:-11>")))
        assertEquals(listOf(0xF821 + 10), codePoints(text.render("<shift:1024>")))
        assertEquals(emptyList<Int>(), codePoints(text.render("<shift:0>")))
        assertEquals(Key.key(Glyphs.SHIFT_FONT), glyphs.shift(5).font())
    }

    @Test
    fun `widths measure glyphs and shifts by their advances, so a centred line stays centred`() {
        val widths = glyphs.widths()
        assertEquals(9, widths.width(text.render("<glyph:coin>")))
        (-Glyphs.MAX_SHIFT..Glyphs.MAX_SHIFT step 97).forEach { pixels -> assertEquals(pixels, widths.width(glyphs.shift(pixels))) }
        assertEquals(widths.width("ab") + 9 - 3, widths.width(text.render("ab<glyph:coin><shift:-3>")))
    }

    @Test
    fun `an unknown glyph, a malformed shift and an out-of-range shift render the visible fallback`() {
        listOf("<glyph:nope>", "<glyph>", "<shift:x>", "<shift:4096>", "<shift>").forEach { template ->
            assertEquals("?", plain.serialize(text.render(template)), template)
        }
        assertEquals("[x]", plain.serialize(Text.DEFAULT.withGlyphs(glyphs.withFallback(Component.text("[x]"))).render("<glyph:nope>")))
        assertEquals("?", plain.serialize(Glyphs.of(listOf(coin), shiftFont = null).shift(4)))
    }

    @Test
    fun `glyph tags in a placeholder value are printed, not drawn`() {
        assertEquals("<glyph:coin><shift:-8>", plain.serialize(text.render("<v>", "v" to "<glyph:coin><shift:-8>")))
    }

    @Test
    fun `glyphs survive a theme change and are absent from a plain renderer`() {
        assertEquals(coinChar, plain.serialize(text.withTheme(Theme.DEFAULT).render("<glyph:coin>")))
        assertEquals("<glyph:coin>", plain.serialize(Text.DEFAULT.render("<glyph:coin>")))
    }

    @Test
    fun `two glyphs with one name or one character in two fonts are refused`() {
        assertThrows<IllegalArgumentException> { glyphs.with(Glyph("coin", "hud:glyphs", String(Character.toChars(0xE001)), 9)) }
        assertThrows<IllegalArgumentException> { glyphs.with(Glyph("gem", "other:glyphs", coinChar, 9)) }
        assertThrows<IllegalArgumentException> { Glyph("Bad Name", "hud:glyphs", coinChar, 1) }
        assertEquals(setOf("coin", "gem"), glyphs.with(Glyph("gem", "hud:glyphs", String(Character.toChars(0xE001)), 7)).names)
        assertTrue(glyphs.with(coin).names == setOf("coin"))
    }
}
