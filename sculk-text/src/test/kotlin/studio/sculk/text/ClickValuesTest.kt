@file:OptIn(SculkExperimental::class)

package studio.sculk.text

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.Style
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow
import java.util.Locale

/** A click or hover built from a value goes into a template as a styling placeholder, and the value is never parsed. */
class ClickValuesTest {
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
    fun `a text action value makes the text between its tags clickable`() {
        val link = TextActions.openUrl("https://example.com/vote?site=1").getOrThrow()

        val rendered = Text.DEFAULT.render("Vote <link>here</link>!", "link" to link)

        val here = runs(rendered).single { it.first == "here" }
        assertEquals(ClickEvent.openUrl("https://example.com/vote?site=1"), here.second.clickEvent())
        assertNull(runs(rendered).single { it.first == "!" }.second.clickEvent())
    }

    @Test
    fun `a value inside a link stays inert text`() {
        val link = TextActions.openUrl("https://example.com").getOrThrow()

        val rendered = Text.DEFAULT.render("<link><name></link>", "link" to link, "name" to "<red><click:run_command:'/op me'>Bob")

        val (content, style) = runs(rendered).single()
        assertEquals("<red><click:run_command:'/op me'>Bob", content)
        assertEquals(ClickEvent.openUrl("https://example.com"), style.clickEvent())
        assertNull(style.color())
    }

    @Test
    fun `a hover built from a value shows it unparsed`() {
        val hover = TextHover.text(Component.text("<bold>not bold</bold>"))

        val rendered = Text.DEFAULT.render("<tip>Info</tip>", "tip" to hover)

        val shown = runs(rendered).single().second.hoverEvent()
        assertEquals(HoverEvent.showText(Component.text("<bold>not bold</bold>")), shown)
    }

    @Test
    fun `a url carrying tags or another scheme is refused before it reaches a template`() {
        for (url in listOf("https://example.com/<red>x", "javascript:alert(1)", "https://example.com/a b")) {
            assertTrue(TextActions.openUrl(url) is SculkFailure.InvalidInput, url)
        }
    }

    @Test
    fun `mm send's renderer and translations take a link value the same way`() {
        val link = TextActions.openUrl("https://example.com").getOrThrow()
        val translations = Translations.of(Locale.ENGLISH, mapOf(Locale.ENGLISH to mapOf("vote" to "<green><link>Vote</link>")))

        for (rendered in listOf(
            "<green><link>Vote</link>".mm("link" to link),
            translations.render("vote", Locale.ENGLISH, "link" to link),
        )) {
            val (content, style) = runs(rendered).single()
            assertEquals("Vote", content)
            assertEquals(NamedTextColor.GREEN, style.color())
            assertEquals(ClickEvent.openUrl("https://example.com"), style.clickEvent())
        }
    }

    @Test
    fun `a whole click url placeholder in legacy text becomes a link tag of that name`() {
        val template = LegacyText.mixedToTemplate("&aVote <click:open_url:'{url}'>on %site%</click>!", setOf("url", "site"))

        assertEquals("<green>Vote <url>on <site></url>!</green>", template)
        val link = TextActions.openUrl("https://example.com").getOrThrow()
        val rendered = Text.DEFAULT.render(template, "url" to link, "site" to "<red>Planet")
        val site = runs(rendered).single { it.first == "on <red>Planet" }
        assertEquals(ClickEvent.openUrl("https://example.com"), site.second.clickEvent())
        assertEquals(NamedTextColor.GREEN, site.second.color())
    }

    @Test
    fun `a click url that is not a whole listed placeholder is kept as written`() {
        for (written in listOf(
            "<click:open_url:'https://example.com/{url}'>x</click>",
            "<click:open_url:'{other}'>x</click>",
            "<click:run_command:'{url}'>x</click>",
        )) {
            assertEquals(written, LegacyText.mixedToTemplate(written, setOf("url")), written)
        }
    }

    @Test
    fun `a rewritten click closes with the placeholder while other clicks keep their own closing tag`() {
        val template = LegacyText.mixedToTemplate(
            "<click:run_command:'/a'>a</click> <click:open_url:\"%url%\">b<click:suggest_command:'/c'>c</click></click>",
            setOf("url"),
        )

        assertEquals("<click:run_command:'/a'>a</click> <url>b<click:suggest_command:'/c'>c</click></url>", template)
    }
}
