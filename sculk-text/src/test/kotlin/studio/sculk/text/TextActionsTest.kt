package studio.sculk.text

import net.kyori.adventure.key.Key
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrNull
import studio.sculk.getOrThrow
import java.util.UUID

@OptIn(SculkExperimental::class)
class TextActionsTest {
    private val mini = MiniMessage.miniMessage()

    private fun Component.serialized(): String = mini.serialize(this)

    private fun Component.flatten(): List<Component> = listOf(this) + children().flatMap { it.flatten() }

    @Test
    fun `an https url becomes an open url click on Adventure 4 and 5 alike`() {
        val action = TextActions.openUrl("https://sculk.studio/docs?a=1").getOrThrow()
        assertEquals(TextAction.Kind.OPEN_URL, action.kind)
        val shown = Component.text("docs").onClick(action).serialized()
        assertTrue("open_url" in shown && "https://sculk.studio/docs?a=1" in shown, shown)
    }

    @Test
    fun `a link from config clicks when its url is good, and keeps its text without a click when it is not`() {
        val good = Text.DEFAULT.render("Vote <site>here</site>!", "site" to TextActions.link("https://vote.example.org/a"))
        val bad = Text.DEFAULT.render("Vote <site>here</site>!", "site" to TextActions.link("javascript:alert(1)"))

        assertEquals("Vote here!", PlainTextComponentSerializer.plainText().serialize(good))
        assertTrue("open_url" in good.serialized(), good.serialized())
        assertEquals("Vote here!", PlainTextComponentSerializer.plainText().serialize(bad))
        assertTrue(bad.flatten().all { it.clickEvent() == null }, bad.serialized())
    }

    @Test
    fun `a refused link leaves a component's own click alone`() {
        val own = TextActions.copy("code").getOrThrow()
        val clicked = Component.text("docs").onClick(own)
        assertEquals(clicked, clicked.onClick(TextActions.link("not a url")))
    }

    @Test
    fun `urls other than http and https are refused`() {
        for (url in listOf(
            "javascript:alert(1)",
            "file:///etc/passwd",
            "ftp://host/x",
            "data:text/html,hi",
            "https://",
            "//host/x",
            "notaurl",
        )) {
            assertTrue(TextActions.openUrl(url) is SculkFailure.InvalidInput, url)
        }
    }

    @Test
    fun `line breaks section signs control characters and lone surrogates are refused in every value`() {
        val bad = listOf("a\nb", "a\rb", "a\u0000b", "§cred", "a\u007fb", "a\uD800b", "a\uDC00")
        for (value in bad) {
            assertTrue(TextActions.copy(value) is SculkFailure.InvalidInput, "copy $value")
            assertTrue(TextActions.suggest(value) is SculkFailure.InvalidInput, "suggest $value")
            assertTrue(TextActions.run("/say", value) is SculkFailure.InvalidInput, "run $value")
        }
        assertNotNull(TextActions.copy("emoji 😀 is fine").getOrNull())
    }

    @Test
    fun `a run argument with a space cannot add arguments of its own`() {
        assertTrue(TextActions.run("/warp", "spawn confirm") is SculkFailure.InvalidInput)
        assertTrue(TextActions.run("/warp", "") is SculkFailure.InvalidInput)
        assertTrue(TextActions.run("warp") is SculkFailure.InvalidInput)
        assertEquals("/warp spawn", TextActions.run("/warp", "spawn").getOrThrow().value)
    }

    @Test
    fun `values longer than the client accepts are refused`() {
        assertTrue(TextActions.suggest("x".repeat(TextActions.MAX_COMMAND_LENGTH + 1)) is SculkFailure.InvalidInput)
        assertTrue(TextActions.openUrl("https://a.b/" + "x".repeat(TextActions.MAX_URL_LENGTH)) is SculkFailure.InvalidInput)
        assertTrue(TextActions.copy("x".repeat(TextActions.MAX_COPY_LENGTH + 1)) is SculkFailure.InvalidInput)
    }

    @Test
    fun `an action tag places a click code built without the value entering the template`() {
        val buy = TextActions.run("/shop", "buy").getOrThrow()
        val rendered = Text.DEFAULT.render(
            "<action:buy>[Buy]</action> <name>",
            withName(TextActions.tags(mapOf("buy" to buy)), "<click:run_command:/op me>"),
        )
        val shown = rendered.serialized()
        assertTrue("/shop buy" in shown, shown)
        assertEquals(1, rendered.flatten().mapNotNull { it.clickEvent() }.toSet().size, shown)
        assertEquals("[Buy] <click:run_command:/op me>", PlainTextComponentSerializer.plainText().serialize(rendered))
    }

    @Test
    fun `an unknown action name is not silently dropped`() {
        val rendered = Text.DEFAULT.render("<action:nope>x</action>", TextActions.tags(emptyMap()))
        assertTrue("<action:nope>" in PlainTextComponentSerializer.plainText().serialize(rendered))
        assertThrows<IllegalArgumentException> { TextActions.tags(mapOf("Bad Name" to TextActions.copy("x").getOrThrow())) }
    }

    @Test
    fun `hovers show text items and entities`() {
        val text = Component.text("a").onHover(TextHover.text(Component.text("tip"))).serialized()
        assertTrue("show_text" in text && "tip" in text, text)
        val item = Component.text("a").onHover(TextHover.item(Key.key("minecraft:diamond"), 3)).serialized()
        assertTrue("show_item" in item, item)
        val entity = Component.text("a").onHover(TextHover.entity(Key.key("minecraft:pig"), UUID(0, 1))).serialized()
        assertTrue("show_entity" in entity, entity)
        assertThrows<IllegalArgumentException> { TextHover.item(Key.key("minecraft:diamond"), 0) }
    }

    private fun withName(actions: net.kyori.adventure.text.minimessage.tag.resolver.TagResolver, name: String) =
        net.kyori.adventure.text.minimessage.tag.resolver.TagResolver.resolver(actions, Text.DEFAULT.placeholders(mapOf("name" to name)))
}
