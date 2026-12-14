@file:OptIn(SculkExperimental::class)

package studio.sculk.text

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.Style
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental

class MixedLegacyTextTest {
    private val plain = PlainTextComponentSerializer.plainText()

    private fun render(template: String, vararg resolvers: TagResolver): Component =
        MiniMessage.miniMessage().deserialize(template, *resolvers)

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
    fun `legacy codes beside tags convert and the tags stay as written`() {
        assertEquals("<red>Hello <bold>world</red>", LegacyText.mixedToTemplate("&cHello <bold>world"))
        val parts = runs(render(LegacyText.mixedToTemplate("&cHello <bold>world</bold> &aagain")))
        assertEquals(listOf("Hello ", "world", " ", "again"), parts.map { it.first })
        assertEquals(NamedTextColor.RED, parts[1].second.color())
        assertTrue(parts[1].second.hasDecoration(TextDecoration.BOLD))
        assertEquals(NamedTextColor.GREEN, parts[3].second.color())
        assertFalse(parts[3].second.hasDecoration(TextDecoration.BOLD))
    }

    @Test
    fun `hex codes in every form convert outside tags`() {
        assertEquals("<#ff8800>a</#ff8800><#12abef>b</#12abef>", LegacyText.mixedToTemplate("&#FF8800a&x&1&2&a&b&e&fb"))
        val blue = runs(render(LegacyText.mixedToTemplate("§x§1§2§a§b§e§fblue <i>x")))[0]
        assertEquals(TextColor.color(0x12abef), blue.second.color())
    }

    @Test
    fun `tag arguments are kept whole, quoted angle brackets and codes included`() {
        val mixed = "&6<click:run_command:'/vote <site>'><hover:show_text:\"&cRed > blue\">Vote</hover></click>"
        assertEquals("<gold>${mixed.removePrefix("&6")}</gold>", LegacyText.mixedToTemplate(mixed))
        val vote = runs(render(LegacyText.mixedToTemplate(mixed))).single()
        assertEquals("Vote", vote.first)
        assertEquals(ClickEvent.runCommand("/vote <site>"), vote.second.clickEvent())
        assertEquals(HoverEvent.Action.SHOW_TEXT, vote.second.hoverEvent()?.action())
        assertEquals("<#ff0000>x</#ff0000><!italic>y</!italic>", LegacyText.mixedToTemplate("<#ff0000>x</#ff0000><!italic>y</!italic>"))
    }

    @Test
    fun `a less-than sign that does not begin a tag is text`() {
        val samples = listOf("a < b", "I <3 you", "x <<y", "1 <2> 3 <not a tag>", "<open", "<a:'unclosed>", "<a:line\nbreak>", "<a:b<c>")
        samples.forEach { text ->
            val template = LegacyText.mixedToTemplate(text)
            assertEquals(text, plain.serialize(render(template)), template)
        }
        assertEquals("a \\< b", LegacyText.mixedToTemplate("a < b"))
    }

    @Test
    fun `escapes the operator wrote stay escapes and other backslashes are text`() {
        assertEquals("\\<bold> is text", LegacyText.mixedToTemplate("\\<bold> is text"))
        assertEquals("<bold> is text", plain.serialize(render(LegacyText.mixedToTemplate("\\<bold> is text"))))
        assertEquals("\\\\<bold>", LegacyText.mixedToTemplate("\\\\<bold>"), "an escaped backslash before a tag leaves the tag a tag")
        assertEquals("C:\\path", plain.serialize(render(LegacyText.mixedToTemplate("C:\\path"))))
    }

    @Test
    fun `known placeholders in braces or percent signs become tags and nothing else does`() {
        val names = setOf("player", "votes")
        assertEquals(
            "<green><player> has <votes> votes, {other} 100% %unknown%</green>",
            LegacyText.mixedToTemplate("&a{player} has %votes% votes, {other} 100% %unknown%", names),
        )
        assertEquals("<player> \\<3 <votes>", LegacyText.toTemplate("%player% <3 {votes}", names))
        assertEquals("{Player}", LegacyText.mixedToTemplate("{Player}", names), "names match exactly as spelled")
        assertEquals("<hover:show_text:'{player}'>x</hover>", LegacyText.mixedToTemplate("<hover:show_text:'{player}'>x</hover>", names))
    }

    @Test
    fun `a converted placeholder takes its value unparsed, so a value never becomes markup`() {
        val template = LegacyText.mixedToTemplate("&eWelcome, {player}!", setOf("player"))
        val shown = render(template, Placeholder.unparsed("player", "<red>&cEvil</red>"))
        assertEquals("Welcome, <red>&cEvil</red>!", plain.serialize(shown))
        assertTrue(runs(shown).all { it.second.color() == NamedTextColor.YELLOW })
    }

    @Test
    fun `a placeholder name outside the naming rule is a programming error`() {
        assertThrows(IllegalArgumentException::class.java) { LegacyText.mixedToTemplate("{Player}", setOf("Player")) }
        assertThrows(IllegalArgumentException::class.java) { LegacyText.toTemplate("%a b%", setOf("a b")) }
    }

    @Test
    fun `plain legacy conversion is unchanged and still escapes every tag`() {
        assertEquals("<red>\\<bold>x</red>", LegacyText.toTemplate("&c<bold>x"))
        assertEquals("<red>\\<bold>x</red>", LegacyText.toTemplate("&c<bold>x", emptySet()))
    }
}
