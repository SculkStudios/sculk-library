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
import org.junit.jupiter.api.assertThrows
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
    fun `export rejects invalid namespaces even when matching names without case`() {
        for (namespace in listOf("Shop", "", "shop_name", "shop.name")) {
            for (ignoreCase in listOf(false, true)) {
                val failure = assertThrows<IllegalArgumentException> { papi.export(registry, namespace, ignoreCase = ignoreCase) }
                assertEquals(
                    "PlaceholderAPI identifier '$namespace' must be a Sculk placeholder namespace: lower-case letters, digits or '-'.",
                    failure.message,
                )
            }
        }
        assertTrue(papi.exported.isEmpty())
        papi.export(registry, "shop-2").getOrThrow().use { assertEquals(setOf("shop-2"), papi.exported) }
    }

    @Test
    fun `case folding matches names and alias literals only when requested and preserves arguments`() {
        val name = PlaceholderArgument.text("name")
        registry.global("shop:price", arguments = listOf(name)) { get(name) }
        papi.export(registry, "shop").getOrThrow().use {
            assertNull(papi.request("shop", "Price:Steve"))
        }
        val aliases = listOf(PlaceholderAlias("old_{name}", "price:{name}"))
        papi.export(registry, "shop", ignoreCase = true, aliases = aliases, unknown = { it }).getOrThrow()
        assertEquals("Steve", papi.request("shop", "PRICE:Steve"))
        assertEquals("Steve", papi.request("shop", "Old_Steve"))
        assertEquals("PRICE", papi.request("shop", "PRICE"))
    }

    @Test
    fun `a refused alias or relational argument keeps the original request for unknown`() {
        val rank = PlaceholderArgument.integer("rank", min = 1)
        registry.global("votes:top", arguments = listOf(rank)) { 1 }
        registry.relational("votes:common", arguments = listOf(rank)) { 2 }
        val aliases = listOf(PlaceholderAlias("top_{rank}", "top:{rank}"))
        papi.export(registry, "votes", aliases = aliases, unknown = { it }).getOrThrow()
        assertEquals("top_0", papi.request("votes", "top_0"))
        assertEquals("common:0", papi.requestRelational("votes", "common:0", steve, steve))
        assertNull(papi.request("votes", "common:1", steve))
    }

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
    fun `an offline player is answered by placeholders registered offline and left as written by the rest`() {
        val totals = mapOf(steve.uniqueId to 42)
        @OptIn(studio.sculk.annotation.SculkExperimental::class)
        registry.audience("votes:total", offline = true) { totals[uniqueId] ?: 0 }
        registry.audience("votes:ping") { 7 }
        registry.global("votes:sites") { 3 }
        papi.export(registry, "votes").getOrThrow()

        assertEquals("42", papi.requestOffline("votes", "total", steve.uniqueId, "Steve"))
        assertEquals("42", papi.request("votes", "total", steve))
        assertNull(papi.requestOffline("votes", "ping", steve.uniqueId, "Steve"))
        assertEquals("3", papi.requestOffline("votes", "sites", steve.uniqueId))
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
    fun `a name with several underscores and digits is exported exactly as it is named`() {
        registry.global("daisyvotes:top_monthly_1_name") { "Steve" }
        papi.export(registry, "daisyvotes").getOrThrow()
        assertEquals("Steve", papi.request("daisyvotes", "top_monthly_1_name"))
    }

    @Test
    fun `an alias serves an older indexed name from one placeholder with arguments`() {
        val period = PlaceholderArgument.choice("period", listOf("daily", "monthly", "all_time").associateWith { it })
        val rank = PlaceholderArgument.integer("rank", 1, 10)
        val field = PlaceholderArgument.choice("field", listOf("name", "votes").associateWith { it })
        registry.global("daisyvotes:top", arguments = listOf(period, rank, field)) { "${get(period)} #${get(rank)} ${get(field)}" }
        val aliases = listOf(
            PlaceholderAlias("top_all_time_{rank}_{field}", "top:all_time:{rank}:{field}"),
            PlaceholderAlias("top_{period}_{rank}_{field}", "top:{period}:{rank}:{field}"),
        )
        papi.export(registry, "daisyvotes", aliases = aliases).getOrThrow()

        assertEquals("monthly #1 name", papi.request("daisyvotes", "top_monthly_1_name"))
        assertEquals("all_time #3 votes", papi.request("daisyvotes", "top_all_time_3_votes"))
        assertEquals("daily #2 name", papi.request("daisyvotes", "top:daily:2:name"))
        assertNull(papi.request("daisyvotes", "top_monthly_11_name"))
        assertNull(papi.request("daisyvotes", "top_monthly"))
    }

    @Test
    fun `a registered name wins over an alias that also matches it`() {
        registry.global("shop:total_today") { "registered" }
        registry.global("shop:total", arguments = listOf(PlaceholderArgument.text("span"))) { "alias" }
        papi.export(registry, "shop", aliases = listOf(PlaceholderAlias("total_{span}", "total:{span}"))).getOrThrow()
        assertEquals("registered", papi.request("shop", "total_today"))
        assertEquals("alias", papi.request("shop", "total_week"))
    }

    @Test
    fun `a hole that may hold an underscore ends where the rest of the name begins`() {
        val id = PlaceholderArgument.text("id")
        val field = PlaceholderArgument.text("field")
        registry.global("votes:goal", arguments = listOf(id, field)) { "${get(id)}/${get(field)}" }
        val aliases = listOf(PlaceholderAlias("goal_{id+}_{field}", "goal:{id}:{field}"))
        papi.export(registry, "votes", aliases = aliases).getOrThrow()

        assertEquals("big_one/votes", papi.request("votes", "goal_big_one_votes"))
        assertEquals("first/votes", papi.request("votes", "goal_first_votes"))
        assertEquals("a__b_/votes", papi.request("votes", "goal_a__b__votes"))
        assertNull(papi.request("votes", "goal_votes"))
        assertNull(papi.request("votes", "goal_a:b_votes"))
        assertThrows<IllegalArgumentException> { PlaceholderAlias("{a+}_{b+}", "goal:{a}:{b}") }
        assertThrows<IllegalArgumentException> { PlaceholderAlias("goal_{id+}", "goal:{id+}") }
        assertThrows<IllegalArgumentException> { PlaceholderAlias("{a}_{a+}", "goal:{a}") }
        assertThrows<IllegalArgumentException> { PlaceholderAlias("{a}{b+}", "goal:{a}:{b}") }
        assertThrows<IllegalArgumentException> { PlaceholderAlias("{a+}{b}_{c}", "goal:{a}:{b}") }
    }

    @Test
    fun `an alias whose placeholder uses a hole its name lacks is refused`() {
        assertThrows<IllegalArgumentException> { PlaceholderAlias("top_{rank}", "top:{period}:{rank}") }
        assertThrows<IllegalArgumentException> { PlaceholderAlias("top_{rank}_{rank}", "top:{rank}") }
        assertThrows<IllegalArgumentException> { PlaceholderAlias("%top%", "top") }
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

    @Test
    fun `an unknown name in the namespace is answered by the unknown fallback with what followed the namespace`() {
        registry.global("votes:sites") { 3 }
        papi.export(registry, "votes", unknown = { params -> if (params.startsWith("legacy")) "" else null }).getOrThrow()
        assertEquals("", papi.request("votes", "legacy_total"))
        assertEquals("", papi.requestOffline("votes", "legacy_total", steve.uniqueId))
        assertNull(papi.request("votes", "missing"))
        assertEquals("3", papi.request("votes", "sites"))
    }

    @Test
    fun `an audience placeholder with no player to answer for is answered by the no-audience fallback`() {
        registry.audience("votes:points") { 12 }
        papi.export(registry, "votes", noAudience = { key -> if (key.tag == "votes_points") "0" else null }).getOrThrow()
        assertEquals("0", papi.request("votes", "points", null))
        assertEquals("0", papi.requestOffline("votes", "points", steve.uniqueId, "Steve"))
        assertEquals("12", papi.request("votes", "points", steve))
    }

    @Test
    fun `a placeholder named as unescaped keeps its markup while the others and the fallbacks are escaped`() {
        registry.global("votes:title_mini") { "<red>Vote" }
        registry.audience("votes:name") { "<red>Eve" }
        val both = setOf("title_mini", "name")
        papi.export(registry, "votes", ignoreCase = true, unescaped = both, noAudience = { "<red>?" }, unknown = { "<red>" })
            .getOrThrow()
            .use {
                assertEquals("<red>Vote", papi.request("votes", "title_mini"))
                assertEquals("<red>Vote", papi.request("votes", "Title_Mini"))
                assertEquals("<red>Eve", papi.request("votes", "name", steve))
                assertEquals("\\<red>?", papi.request("votes", "name"))
                assertEquals("\\<red>", papi.request("votes", "missing"))
            }
        papi.export(registry, "votes", ignoreCase = false, unescaped = setOf("title_mini")).getOrThrow()
        assertEquals("\\<red>Eve", papi.request("votes", "name", steve))
    }

    @Test
    fun `unknown answers a refused argument with the original parameters and the export escapes the answer`() {
        registry.global("votes:price", arguments = listOf(PlaceholderArgument.integer("count", 1, 64))) { 1 }
        papi.export(registry, "votes", unknown = { "<red>$it" }, noAudience = { "0" }).getOrThrow()
        assertEquals("\\<red>price:many", papi.request("votes", "price:many"))
        assertEquals("\\<red>price:0", papi.requestOffline("votes", "price:0", steve.uniqueId))
    }

    @Test
    fun `a fallback is escaped as a value is`() {
        registry.audience("votes:points") { 12 }
        papi.export(registry, "votes", unknown = { "<red>?" }, noAudience = { "<red>0" }).getOrThrow()
        assertEquals("\\<red>?", papi.request("votes", "missing"))
        assertEquals("\\<red>0", papi.request("votes", "points", null))
    }

    @Test
    fun `a plugin compiled against 6_2 still exports through the four-argument export and its defaults`() {
        registry.global("votes:total") { 7 }
        registry.global("points:total") { 9 }
        registry.global("ranks:total") { 3 }
        val bridge = PlaceholderApiBridge::class.java
        val registryType = PlaceholderRegistry::class.java
        val escapingType = ExportEscaping::class.java
        val listType = List::class.java
        val maskType = Int::class.javaPrimitiveType
        bridge.getMethod("export", registryType, String::class.java, escapingType, listType)
            .invoke(papi, registry, "votes", ExportEscaping.MINIMESSAGE, emptyList<PlaceholderAlias>())
        // Called with only the registry and namespace: the mask marks escaping and aliases as defaulted.
        bridge.getMethod("export\$default", bridge, registryType, String::class.java, escapingType, listType, maskType, Any::class.java)
            .invoke(null, papi, registry, "points", null, null, 0b1100, null)
        Class.forName("${bridge.name}\$DefaultImpls")
            .getMethod("export\$default", bridge, registryType, String::class.java, escapingType, listType, maskType, Any::class.java)
            .invoke(null, papi, registry, "ranks", null, null, 0b1100, null)
        assertEquals(setOf("votes", "points", "ranks"), papi.exported)
        assertEquals("9", papi.request("points", "total"))
    }

    private class Viewer(val uniqueId: UUID) : Audience {
        private val pointers = Pointers.builder().withStatic(Identity.UUID, uniqueId).build()

        override fun pointers(): Pointers = pointers
    }

    private fun Component.plain(): String = PlainTextComponentSerializer.plainText().serialize(this)
}
