package studio.sculk.placeholderapi

import net.kyori.adventure.audience.Audience
import net.kyori.adventure.identity.Identity
import net.kyori.adventure.pointer.Pointers
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.SculkFailure
import studio.sculk.execution.SculkScope
import studio.sculk.getOrThrow
import studio.sculk.placeholder.PlaceholderArgument
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.placeholderapi.testing.FakePlaceholderApi
import studio.sculk.testkit.FakeExecutor
import studio.sculk.text.Text
import java.util.UUID

class PlaceholderApiTest {
    private val scope = SculkScope.root("plugin", FakeExecutor()) { throw it }
    private val registry = PlaceholderRegistry(scope)
    private val papi = FakePlaceholderApi()
    private val text = Text.DEFAULT
    private val steve = Viewer(UUID.randomUUID())

    @Test
    fun `a PlaceholderAPI value is inserted as a component and never parsed as MiniMessage`() {
        papi.set("player_name", "<red>Steve</red>")
        val line = text.render("Hi <papi:'player_name'>", papi.resolver(null))
        assertEquals("Hi <red>Steve</red>", line.plain())
    }

    @Test
    fun `legacy colour codes in a value become component colours`() {
        papi.set("rank", "§aVIP")
        val line = text.render("<papi:rank>", papi.resolver(null))
        assertEquals(NamedTextColor.GREEN, line.children().firstOrNull()?.color() ?: line.color())
    }

    @Test
    fun `an unknown placeholder is shown as PlaceholderAPI leaves it`() {
        assertEquals("%nope_value%", text.render("<papi:nope_value>", papi.resolver(null)).plain())
    }

    @Test
    fun `an identifier with percent signs is refused and left as written`() {
        papi.set("player_name", "Steve")
        val rendered = text.render("<papi:'%player_name%'>", papi.resolver(null)).plain()
        assertEquals("<papi:'%player_name%'>", rendered)
    }

    @Test
    fun `an exported global placeholder answers with its arguments`() {
        val count = PlaceholderArgument.integer("count", 1, 64)
        registry.global("shop:price", arguments = listOf(count)) { 5 * get(count) }
        papi.export(registry, "shop").getOrThrow()
        assertEquals("15", papi.request("shop", "price:3"))
    }

    @Test
    fun `an exported audience placeholder answers only for an online player`() {
        registry.audience("shop:balance") { 120 }
        papi.export(registry, "shop").getOrThrow()
        assertEquals("120", papi.request("shop", "balance", steve))
        assertNull(papi.request("shop", "balance", null))
    }

    @Test
    fun `a placeholder registered after the export is served too`() {
        papi.export(registry, "shop").getOrThrow()
        registry.global("shop:open") { "yes" }
        assertEquals("yes", papi.request("shop", "open"))
    }

    @Test
    fun `an exported component keeps its colour as a legacy code`() {
        registry.global("shop:state", format = { value: String -> Component.text(value, NamedTextColor.RED) }) { "closed" }
        papi.export(registry, "shop").getOrThrow()
        assertEquals("§cclosed", papi.request("shop", "state"))
    }

    @Test
    fun `an exported value a player wrote cannot become a click for a plugin that parses MiniMessage`() {
        registry.audience("chat:nick") { "<click:run_command:'/op Eve'>Eve" }
        papi.export(registry, "chat").getOrThrow()

        val answer = papi.request("chat", "nick", steve)
        val parsed = MiniMessage.miniMessage().deserialize("Hi ${answer.orEmpty()}")

        assertEquals("Hi <click:run_command:'/op Eve'>Eve", parsed.plain())
        assertNull(parsed.clickEvent())
        assertTrue(parsed.children().all { it.clickEvent() == null })
    }

    @Test
    fun `an export without escaping hands the value over as rendered`() {
        registry.global("motd:line", format = { value: String -> Component.text(value, NamedTextColor.RED) }) { "<b>hi" }
        papi.export(registry, "motd", ExportEscaping.NONE).getOrThrow()
        assertEquals("§c<b>hi", papi.request("motd", "line"))
    }

    @Test
    fun `a relational placeholder answers only as a relational request`() {
        registry.relational("team:relation") { "ally" }
        papi.export(registry, "team").getOrThrow()
        assertEquals("ally", papi.requestRelational("team", "relation", steve, Viewer(UUID.randomUUID())))
        assertNull(papi.request("team", "relation", steve))
    }

    @Test
    fun `a namespace another expansion holds is refused`() {
        papi.export(registry, "shop").getOrThrow()
        assertInstanceOf(SculkFailure.InvalidInput::class.java, papi.export(registry, "shop"))
    }

    @Test
    fun `an unknown placeholder or bad argument is left for PlaceholderAPI to show`() {
        registry.global("shop:price", arguments = listOf(PlaceholderArgument.integer("count", 1, 64))) { 1 }
        papi.export(registry, "shop").getOrThrow()
        assertNull(papi.request("shop", "missing"))
        assertNull(papi.request("shop", "price:many"))
    }

    private class Viewer(id: UUID) : Audience {
        private val pointers = Pointers.builder().withStatic(Identity.UUID, id).build()

        override fun pointers(): Pointers = pointers
    }

    private fun Component.plain(): String = PlainTextComponentSerializer.plainText().serialize(this)
}
