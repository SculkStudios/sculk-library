@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.presentation

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.text.Text
import java.lang.reflect.Proxy
import java.util.UUID

/** The render graph without a server: what is sent, when, and what is not. */
class HudEngineTest {
    private val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, _, _ ->
        error("the engine must not call the player")
    } as Player

    private val values = mutableMapOf("coins" to "10", "online" to "3")

    // `<coins>` and `<online>` stand for placeholders: rendering records them as used.
    private fun render(template: String): Rendered {
        val used = values.keys.filter { "<$it>" in template }.toSet()
        val text = used.fold(template) { acc, key -> acc.replace("<$key>", values.getValue(key)) }
        return Rendered(Component.text(text), used)
    }

    private class Recorder : HudSink {
        val sent = mutableListOf<String>()
        var yieldSidebar = false
        var sidebarCalls = 0
        private val plain = PlainTextComponentSerializer.plainText()

        override fun actionBar(text: Component) {
            sent += "bar:${plain.serialize(text)}"
        }

        override fun bar(id: String, shown: Shown.Bar?) {
            sent += "boss:$id:${shown?.let { plain.serialize(it.title) + "@" + it.progress } ?: "hidden"}"
        }

        override fun tabList(shown: Shown.TabList?) {
            sent += "tab:${shown?.let { plain.serialize(it.header) } ?: "hidden"}"
        }

        var yieldNames = false

        override fun nametag(shown: Shown.Nametag?, perViewer: PerViewer<NametagText>?): Boolean {
            if (yieldNames && shown != null) return false
            sent += "tag:${shown?.let { plain.serialize(it.prefix) + "|" + plain.serialize(it.suffix) } ?: "hidden"}"
            return true
        }

        override fun belowName(shown: Shown.BelowName?, perViewer: PerViewer<Component>?): Boolean {
            if (yieldNames && shown != null) return false
            sent += "below:${shown?.let { plain.serialize(it.text) } ?: "hidden"}"
            return true
        }

        override fun sidebar(shown: Shown.Sidebar?): Boolean {
            sidebarCalls++
            if (yieldSidebar && shown != null) return false
            sent += "side:${shown?.lines?.joinToString("|") { plain.serialize(it) } ?: "hidden"}"
            return true
        }
    }

    private val sink = Recorder()

    private class Viewer(override val id: UUID = UUID.randomUUID()) : BoardViewer

    private fun engine(build: HudBuilder.() -> Unit) = HudEngine(hud(build), player, ::render, sink)

    @Test
    fun `a per-viewer nametag renders the relational tag for each viewer and a change to it redraws the nametag`() {
        val ally = UUID.randomUUID()
        val enemy = UUID.randomUUID()
        val relation = mutableMapOf(ally to "ally", enemy to "enemy")
        val seen = mutableListOf<String>()
        val perViewer = object : HudSink by sink {
            override val perViewer: Boolean get() = true

            override fun nametag(shown: Shown.Nametag?, perViewer: PerViewer<NametagText>?): Boolean {
                val plain = PlainTextComponentSerializer.plainText()
                listOf(ally, enemy).forEach { viewer ->
                    seen += perViewer?.forViewer(viewer)?.let { plain.serialize(it.prefix) } ?: "shared"
                }
                return true
            }
        }
        // `<rel>` stands for a relational placeholder: the shared render leaves it unclaimed.
        val renderFor: ViewerRender = { viewer, template ->
            val used = if ("<rel>" in template) setOf("rel") else emptySet()
            Rendered(Component.text(template.replace("<rel>", relation.getValue(viewer))), used)
        }
        val hud = HudEngine(hud { nametag(prefix = "<rel> ") }, player, ::render, perViewer, renderFor)
        hud.wake(0)
        assertEquals(listOf("ally ", "enemy "), seen)
        seen.clear()
        relation[enemy] = "ally"
        assertTrue(hud.mark("rel"), "the relational tag marks the nametag")
        hud.wake(1)
        assertEquals(listOf("ally ", "ally "), seen)

        seen.clear()
        val plainHud = HudEngine(hud { nametag(prefix = "Coins <coins>") }, player, ::render, perViewer, renderFor)
        plainHud.wake(0)
        assertEquals(listOf("shared", "shared"), seen, "without a relational tag every viewer gets the shared text")
    }

    @Test
    fun `a viewer who appears is rendered the names that differ per viewer, unless those are about to draw for everyone`() {
        val viewers = mutableListOf(UUID.randomUUID(), UUID.randomUUID())
        val joiner = Viewer()
        val late = joiner.id
        val rendered = mutableListOf<Pair<UUID, String>>()
        val handed = mutableListOf<String>()
        val boards = object : HudSink by sink {
            override val perViewer: Boolean get() = true

            override fun nametag(shown: Shown.Nametag?, perViewer: PerViewer<NametagText>?): Boolean {
                viewers.forEach { perViewer?.forViewer(it) }
                return true
            }

            override fun belowName(shown: Shown.BelowName?, perViewer: PerViewer<Component>?): Boolean {
                viewers.forEach { perViewer?.forViewer(it) }
                return true
            }

            override fun nametagFor(viewer: BoardViewer, text: NametagText): Boolean =
                handed.add("${viewer.id} ${PlainTextComponentSerializer.plainText().serialize(text.prefix)}")

            override fun belowNameFor(viewer: BoardViewer, text: Component) = error("the below-name line is the same for everyone")
        }
        val renderFor: ViewerRender = { viewer, template ->
            rendered += viewer to template
            if ("<rel>" in template) {
                Rendered(Component.text(template.replace("<rel>", "ally")), setOf("rel"))
            } else {
                Rendered(Component.text(template), emptySet())
            }
        }
        val layout = hud {
            nametag(prefix = "<rel> ")
            belowName("Same")
            sidebar("Title", "Coins <coins>")
        }
        val hud = HudEngine(layout, player, ::render, boards, renderFor)
        hud.appeared(listOf(joiner))
        assertTrue(rendered.isEmpty(), "nothing has been drawn yet, so the first draw covers them")
        hud.wake(0)
        sink.sent.clear()
        rendered.clear()

        viewers += late
        hud.appeared(listOf(joiner))
        assertEquals(listOf(late to "<rel> ", late to ""), rendered)
        assertEquals(listOf("$late ally "), handed)
        hud.wake(1)
        assertTrue(sink.sent.isEmpty(), "the sidebar did not draw again: ${sink.sent}")

        rendered.clear()
        assertTrue(hud.mark("rel"))
        hud.appeared(listOf(joiner))
        assertTrue(rendered.isEmpty(), "the draw that is due renders for them too")
        hud.wake(2)
        assertEquals(viewers, rendered.filter { it.second == "<rel> " }.map { it.first })
    }

    @Test
    fun `a render that fails for one viewer who appears keeps no other from their own text`() {
        val (broken, healthy) = List(2) { Viewer() }
        val handed = mutableListOf<Pair<BoardViewer, Component>>()
        val boards = object : HudSink by sink {
            override val perViewer: Boolean get() = true

            override fun nametag(shown: Shown.Nametag?, perViewer: PerViewer<NametagText>?): Boolean {
                perViewer?.forViewer(healthy.id)
                return true
            }

            override fun belowName(shown: Shown.BelowName?, perViewer: PerViewer<Component>?): Boolean {
                perViewer?.forViewer(healthy.id)
                return true
            }

            override fun nametagFor(viewer: BoardViewer, text: NametagText): Boolean = handed.add(viewer to text.prefix)

            override fun belowNameFor(viewer: BoardViewer, text: Component): Boolean = handed.add(viewer to text)
        }
        var fails = true
        val layout = hud {
            nametag(prefix = "<rel> ")
            belowName("<rel>")
        }
        val failures = mutableListOf<Exception>()
        val renderFor: ViewerRender = { viewer, template ->
            if (viewer == broken.id && fails) {
                fails = false
                error("relation unknown")
            }
            Rendered(Component.text(template), setOf("rel"))
        }
        val hud = HudEngine(layout, player, ::render, boards, renderFor, failures::add)
        hud.wake(0)

        assertFalse(hud.appeared(listOf(broken, healthy)))
        assertEquals(listOf("relation unknown"), failures.map { it.message })
        val line = Component.text("<rel>")
        assertEquals(listOf(healthy to Component.text("<rel> "), broken to line, healthy to line), handed)
    }

    @Test
    fun `a surface that failed as it was drawn is drawn again, though it is back to what was there before`() {
        var breaks = false
        val failing = object : HudSink by sink {
            override fun sidebar(shown: Shown.Sidebar?): Boolean {
                check(!breaks) { "sent in part" }
                return sink.sidebar(shown)
            }
        }
        val hud = HudEngine(hud { sidebar("Title", "Coins <coins>") }, player, ::render, failing)
        hud.wake(0)
        values["coins"] = "11"
        hud.mark("coins")
        breaks = true
        assertThrows<IllegalStateException> { hud.wake(1) }
        breaks = false
        values["coins"] = "10"
        hud.mark("coins")
        hud.wake(2)
        assertEquals(listOf("side:Coins 10", "side:Coins 10"), sink.sent)
    }

    @Test
    fun `per-viewer nametags and below-name lines resolve each animation frame with the viewer's values`() {
        val layout = hud {
            animation("spin", 5, "A", "B")
            animation("nested", 5, "X<relation>", "Y<relation>")
            nametag("<spin>", "<relation>")
            belowName("<nested>")
        }
        var now = 0L
        val renderer = HudRenderer(layout, Text.DEFAULT, { now })
        val viewers = mapOf(UUID.randomUUID() to "ally", UUID.randomUUID() to "enemy")
        val seen = mutableListOf<String>()
        val plain = PlainTextComponentSerializer.plainText()
        val board = object : HudSink by sink {
            override val perViewer: Boolean get() = true

            override fun nametag(shown: Shown.Nametag?, perViewer: PerViewer<NametagText>?): Boolean {
                viewers.keys.forEach { viewer ->
                    val tag = requireNotNull(perViewer?.forViewer(viewer))
                    seen += plain.serialize(tag.prefix) + plain.serialize(tag.suffix)
                }
                return true
            }

            override fun belowName(shown: Shown.BelowName?, perViewer: PerViewer<Component>?): Boolean {
                viewers.keys.forEach { seen += plain.serialize(requireNotNull(perViewer?.forViewer(it))) }
                return true
            }
        }
        val pair: ViewerRender = { viewer, template ->
            renderer.render(template, Placeholder.unparsed("relation", viewers.getValue(viewer)))
        }
        val engine = HudEngine(layout, player, { renderer.render(it, TagResolver.empty()) }, board, pair)
        assertEquals(5L, engine.wake(now))
        assertEquals(listOf("Aally", "Aenemy", "Xally", "Xenemy"), seen)
        seen.clear()
        now = 5
        assertEquals(10L, engine.wake(now))
        assertEquals(listOf("Bally", "Benemy", "Yally", "Yenemy"), seen)
    }

    @Test
    fun `sidebar sections stack by priority around the layout's own lines and redraw only the sidebar as they change`() {
        val sections = mutableListOf<SidebarSection>()
        val engine = HudEngine(
            hud {
                sidebar("Title", "Own")
                actionBar("Bar")
            },
            player,
            ::render,
            sink,
        ) { sections }
        engine.wake(0)
        sink.sent.clear()
        sections += SidebarSection("quests", listOf("Quest"), priority = -1)
        sections += SidebarSection("event", listOf("Event", "Ends soon"), priority = 5)
        sections += SidebarSection("coins", listOf("Coins <coins>"))
        engine.wake(1)
        assertEquals(listOf("side:Event|Ends soon|Own|Coins 10|Quest"), sink.sent, "the layout's lines lead their priority")
        sink.sent.clear()
        sections.removeAt(1)
        engine.wake(2)
        assertEquals(listOf("side:Own|Coins 10|Quest"), sink.sent)
        sink.sent.clear()
        values["coins"] = "11"
        engine.mark("coins")
        engine.wake(3)
        assertEquals(listOf("side:Own|Coins 11|Quest"), sink.sent, "a section's placeholders redraw it like the layout's own")
    }

    @Test
    fun `a sidebar section shows while its condition holds and the lowest-ranked lines give way past fifteen`() {
        var shown = false
        val sections = listOf(
            SidebarSection("vip", listOf("VIP"), priority = 1, showWhen = { shown }),
            SidebarSection("filler", List(15) { "Line $it" }, priority = -1),
        )
        val engine = HudEngine(hud { sidebar("Title", "Own") }, player, ::render, sink) { sections }
        assertEquals(20L, engine.wake(0), "a section's condition is checked again within a second")
        assertEquals("side:Own|" + List(14) { "Line $it" }.joinToString("|"), sink.sent.single())
        sink.sent.clear()
        shown = true
        engine.wake(20)
        assertEquals("side:VIP|Own|" + List(13) { "Line $it" }.joinToString("|"), sink.sent.single())
        assertThrows<IllegalArgumentException> { SidebarSection("empty", emptyList()) }
    }

    @Test
    fun `lines returning from a hidden section or beyond the line limit show the current value immediately`() {
        var visible = true
        val sections = mutableListOf(SidebarSection("coins", listOf("<coins>"), showWhen = { visible }))
        val engine = HudEngine(hud { sidebar("Title", "Own") }, player, ::render, sink) { sections }
        engine.wake(0)
        assertEquals("side:Own|10", sink.sent.last())
        visible = false
        engine.wake(20)
        values["coins"] = "20"
        assertEquals(false, engine.mark("coins"))
        visible = true
        engine.wake(40)
        assertEquals("side:Own|20", sink.sent.last())

        sections += SidebarSection("event", List(15) { "Event $it" }, priority = 1)
        engine.wake(41)
        values["coins"] = "30"
        assertEquals(false, engine.mark("coins"))
        sections.removeLast()
        engine.wake(42)
        assertEquals("side:Own|30", sink.sent.last())
    }

    @Test
    fun `the first wake draws everything and a quiet HUD sends nothing more`() {
        val hud = engine {
            tabList("Online <online>", "footer")
            sidebar("Title", "Coins <coins>", "Static")
        }
        assertNull(hud.wake(0))
        assertEquals(listOf("tab:Online 3", "side:Coins 10|Static"), sink.sent)
        sink.sent.clear()
        assertNull(hud.wake(500))
        assertEquals(emptyList<String>(), sink.sent)
    }

    @Test
    fun `a change renders again only the lines that used the changed tag, and the surface still shows every line`() {
        val rendered = mutableListOf<String>()
        val hud = HudEngine(
            hud { sidebar("Title", "Coins <coins>", "Online <online>", "Static", "Also static") },
            player,
            { template ->
                rendered += template
                render(template)
            },
            sink,
        )
        hud.wake(0)
        assertEquals(5, rendered.size)
        rendered.clear()
        sink.sent.clear()
        values["coins"] = "11"
        hud.mark("coins")
        hud.wake(1)
        assertEquals(listOf("Coins <coins>"), rendered)
        assertEquals(listOf("side:Coins 11|Online 3|Static|Also static"), sink.sent)
        rendered.clear()
        hud.markAll()
        hud.wake(2)
        assertEquals(5, rendered.size, "a full redraw, as refresh() asks, renders every line again")
    }

    @Test
    fun `a wake with nothing changed renders nothing and sends nothing`() {
        var renders = 0
        val hud = HudEngine(
            hud {
                actionBar("Coins <coins>")
                bar("event", "Event <online>")
                tabList("Online <online>", "footer")
                sidebar("Title", "Coins <coins>", "Static")
            },
            player,
            { template ->
                renders++
                render(template)
            },
            sink,
        )
        val start = 1_000_000L
        hud.wake(start)
        renders = 0
        sink.sent.clear()
        // Inside the action bar's resend interval, so every wake is idle. Bytes per idle wake are measured
        // by the HUD JMH benchmark: a unit test's allocation count depends on how far the JIT has compiled.
        repeat(1_000) { hud.wake(start + 1 + it % 29L) }
        assertEquals(0, renders, "an idle wake rendered a template")
        assertEquals(emptyList<String>(), sink.sent, "an idle wake sent something")
    }

    @Test
    fun `a placeholder change redraws only the surfaces that used it, and only when the output changed`() {
        val hud = engine {
            tabList("Online <online>", "footer")
            sidebar("Title", "Coins <coins>")
        }
        hud.wake(0)
        sink.sent.clear()
        assertEquals(false, hud.mark("unused"))
        assertEquals(true, hud.mark("coins"))
        hud.wake(1)
        assertEquals(emptyList<String>(), sink.sent, "the value did not change, so nothing is sent")
        values["coins"] = "11"
        hud.mark("coins")
        hud.wake(2)
        assertEquals(listOf("side:Coins 11"), sink.sent)
    }

    @Test
    fun `a manual surface ignores placeholder changes and redraws only when the whole HUD is refreshed`() {
        val hud = engine {
            tabList("Online <online>", "footer", update = Update.Manual)
            sidebar("Title", "Online <online>")
        }
        hud.wake(0)
        sink.sent.clear()
        values["online"] = "4"
        assertEquals(true, hud.mark("online"), "the sidebar still listens")
        hud.wake(1)
        assertEquals(listOf("side:Online 4"), sink.sent)
        hud.markAll()
        hud.wake(2)
        assertEquals(listOf("side:Online 4", "tab:Online 4"), sink.sent)
    }

    @Test
    fun `a change to a tag only a manual surface used wakes nothing`() {
        val hud = engine { tabList("Online <online>", "footer", update = Update.Manual) }
        hud.wake(0)
        assertEquals(false, hud.mark("online"))
    }

    @Test
    fun `a manual action bar is resent as it was rendered, not rendered again`() {
        val hud = engine { actionBar("Coins <coins>", update = Update.Manual) }
        hud.wake(0)
        values["coins"] = "99"
        hud.wake(40)
        assertEquals(listOf("bar:Coins 10", "bar:Coins 10"), sink.sent)
    }

    @Test
    fun `a tag a surface stops using no longer marks it`() {
        val hud = engine { tabList("Online <online>", "footer") }
        hud.wake(0)
        assertEquals(true, hud.mark("online"))
        values.remove("online")
        hud.wake(1)
        assertEquals(false, hud.mark("online"))
    }

    @Test
    fun `an interval redraws on time and says when to wake next`() {
        val hud = engine { bar("event", "Coins <coins>", update = Update.Every(20)) }
        assertEquals(20L, hud.wake(0))
        values["coins"] = "12"
        assertEquals(20L, hud.wake(5))
        assertEquals(listOf("boss:event:Coins 10@1.0"), sink.sent)
        assertEquals(40L, hud.wake(20))
        assertEquals(listOf("boss:event:Coins 10@1.0", "boss:event:Coins 12@1.0"), sink.sent)
    }

    @Test
    fun `a condition hides and shows its surface and is checked every second`() {
        var shown = true
        val hud = engine { tabList("Online <online>", "footer", showWhen = { shown }) }
        assertEquals(20L, hud.wake(0))
        shown = false
        hud.wake(20)
        shown = true
        hud.wake(40)
        assertEquals(listOf("tab:Online 3", "tab:hidden", "tab:Online 3"), sink.sent)
    }

    @Test
    fun `an action bar is resent before the client fades it`() {
        val hud = engine { actionBar("Coins <coins>") }
        assertEquals(40L, hud.wake(0))
        hud.wake(10)
        assertEquals(80L, hud.wake(40))
        assertEquals(listOf("bar:Coins 10", "bar:Coins 10"), sink.sent)
    }

    @Test
    fun `a sidebar yields to another plugin's board and tries again`() {
        sink.yieldSidebar = true
        val hud = engine { sidebar("Title", "Coins <coins>") }
        assertEquals(20L, hud.wake(0))
        assertEquals(emptyList<String>(), sink.sent)
        sink.yieldSidebar = false
        assertNull(hud.wake(20))
        assertEquals(listOf("side:Coins 10"), sink.sent)
    }

    @Test
    fun `a yielded sidebar retries even when its value returns to the last accepted draw`() {
        val hud = engine { sidebar("Title", "Coins <coins>") }
        hud.wake(0)
        sink.yieldSidebar = true
        values["coins"] = "11"
        hud.mark("coins")
        assertEquals(21L, hud.wake(1))
        values["coins"] = "10"
        hud.mark("coins")
        assertEquals(22L, hud.wake(2))
        assertEquals(3, sink.sidebarCalls)
        sink.yieldSidebar = false
        assertNull(hud.wake(22))
        assertEquals(listOf("side:Coins 10", "side:Coins 10"), sink.sent)
        hud.mark("coins")
        assertNull(hud.wake(23))
        assertEquals(4, sink.sidebarCalls)
    }

    @Test
    fun `a nametag and below-name line redraw on change and yield to another plugin's team or slot`() {
        sink.yieldNames = true
        val hud = engine {
            nametag(prefix = "[<coins>] ")
            belowName("Coins <coins>")
        }
        assertEquals(20L, hud.wake(0))
        assertEquals(emptyList<String>(), sink.sent)
        sink.yieldNames = false
        assertNull(hud.wake(20))
        assertEquals(listOf("tag:[10] |", "below:Coins 10"), sink.sent)
        values["coins"] = "11"
        assertEquals(true, hud.mark("coins"))
        hud.wake(21)
        assertEquals(listOf("tag:[10] |", "below:Coins 10", "tag:[11] |", "below:Coins 11"), sink.sent)
        hud.close()
        assertEquals(listOf("tag:hidden", "below:hidden"), sink.sent.takeLast(2))
    }

    @Test
    fun `closing removes everything that is shown`() {
        val hud = engine {
            bar("a", "A")
            tabList("H", "F")
            sidebar("Title", "Line")
        }
        hud.wake(0)
        sink.sent.clear()
        hud.close()
        assertEquals(listOf("boss:a:hidden", "tab:hidden", "side:hidden"), sink.sent)
    }

    @Test
    fun `closing hides the nametag and below-name line before the sidebar gives its board back`() {
        val hud = engine {
            sidebar("Title", "Line")
            nametag("[x]")
            belowName("y")
        }
        hud.wake(0)
        sink.sent.clear()
        hud.close()
        assertEquals(listOf("tag:hidden", "below:hidden", "side:hidden"), sink.sent)
    }

    @Test
    fun `a layout shows one of each surface at most`() {
        assertThrows<IllegalArgumentException> {
            hud {
                tabList("a", "b")
                tabList("c", "d")
            }
        }
        assertThrows<IllegalArgumentException> {
            hud {
                bar("x", "one")
                bar("x", "two")
            }
        }
        assertThrows<IllegalArgumentException> { hud { sidebar("t", *Array(16) { "line" }) } }
        assertThrows<IllegalArgumentException> {
            hud {
                nametag("a")
                nametag("b")
            }
        }
    }
}
