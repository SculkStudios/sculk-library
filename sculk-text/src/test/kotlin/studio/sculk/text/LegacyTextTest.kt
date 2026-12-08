@file:OptIn(SculkExperimental::class)

package studio.sculk.text

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.Style
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental

class LegacyTextTest {
    private val plain = PlainTextComponentSerializer.plainText()

    private fun render(legacy: String): Component = MiniMessage.miniMessage().deserialize(LegacyText.toTemplate(legacy))

    // Each run of text with the style it ends up with, as a client would draw it.
    private fun runs(component: Component): List<Pair<String, Style>> {
        val out = mutableListOf<Pair<String, Style>>()
        fun walk(node: Component, inherited: Style) {
            val style = node.style().merge(inherited, Style.Merge.Strategy.IF_ABSENT_ON_TARGET)
            if (node is TextComponent && node.content().isNotEmpty()) out += node.content() to style
            node.children().forEach { walk(it, style) }
        }
        walk(component, Style.empty())
        return out
    }

    @Test
    fun `colour and decoration codes become tags, and a colour ends the decorations before it`() {
        assertEquals("<dark_green>Cool <bold>Sword</bold></dark_green>", LegacyText.toTemplate("&2Cool &lSword"))
        val parts = runs(render("&a&lHi &cthere"))
        assertEquals("Hi " to NamedTextColor.GREEN, parts[0].first to parts[0].second.color())
        assertEquals(true, parts[0].second.hasDecoration(TextDecoration.BOLD))
        assertEquals("there" to NamedTextColor.RED, parts[1].first to parts[1].second.color())
        assertFalse(parts[1].second.hasDecoration(TextDecoration.BOLD))
    }

    @Test
    fun `hex colours read in both the ampersand-hash and the x form, with either marker`() {
        assertEquals(TextColor.color(0xff8800), runs(render("&#FF8800orange"))[0].second.color())
        assertEquals(TextColor.color(0x12abef), runs(render("&x&1&2&a&b&e&fblue"))[0].second.color())
        assertEquals(TextColor.color(0x12abef), runs(render("§x§1§2§a§b§e§fblue"))[0].second.color())
        assertEquals(NamedTextColor.GOLD, runs(render("§6gold"))[0].second.color())
    }

    @Test
    fun `reset closes everything open`() {
        val parts = runs(render("&c&nred&rplain"))
        assertEquals(null, parts[1].second.color())
        assertFalse(parts[1].second.hasDecoration(TextDecoration.UNDERLINED))
    }

    @Test
    fun `angle brackets and backslashes stay text, so no tag is smuggled through`() {
        val legacy = "&a<red>not red</red> \\<bold> a\\b <click:run_command:/op me>x"
        val rendered = render(legacy)
        assertEquals("<red>not red</red> \\<bold> a\\b <click:run_command:/op me>x", plain.serialize(rendered))
        assertTrue(runs(rendered).all { it.second.clickEvent() == null && it.second.color() == NamedTextColor.GREEN })
    }

    @Test
    fun `text that is not a code is kept as written`() {
        assertEquals("Fish & Chips 100%", plain.serialize(render("Fish & Chips 100%")))
        assertEquals("&zodd &x", plain.serialize(render("&zodd &x&1&2")), "a short x form is text, and the colours after it still apply")
        assertEquals("trailing &", plain.serialize(render("trailing &")))
        assertFalse(LegacyText.isLegacy("Fish & Chips"))
        assertTrue(LegacyText.isLegacy("&aGreen"))
        assertTrue(LegacyText.isLegacy("§#abcdef? no: &#abcdef"))
    }
}
