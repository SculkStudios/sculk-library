@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation.testing

import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.Style
import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.presentation.SidebarAlign
import studio.sculk.presentation.SidebarLine
import studio.sculk.presentation.SidebarSection
import studio.sculk.presentation.Update
import studio.sculk.presentation.hud
import java.lang.reflect.Proxy

class FakeHudTest {
    private val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
        if (method.name == "getName") "Steve" else null
    } as Player

    @Test
    fun `a snapshot writes every surface shown as plain text`() {
        val layout = hud {
            actionBar("<muted>Coins: 10")
            bar("event", "<warning>Event", progress = { 0.5f })
            tabList("Header", "Footer")
            sidebar("<primary>Sculk", "Online: 3", "Rank: Ada")
        }
        val expected = """
            action bar: Coins: 10
            bar event: Event (0.5, PURPLE, PROGRESS)
            tab list: Header / Footer
            sidebar: Sculk
              Online: 3
              Rank: Ada
        """.trimIndent()
        assertEquals(expected, FakeHud(layout, player).snapshot())
    }

    @Test
    fun `a sidebar section shows in the snapshot until its handle closes`() {
        val fake = FakeHud(hud { sidebar("Sculk", "Online: 3") }, player)
        val handle = fake.section(SidebarSection("event", listOf("Event: Koth"), priority = 1))
        fake.advance(1)
        assertEquals("sidebar: Sculk\n  Event: Koth\n  Online: 3", fake.snapshot())
        handle.close()
        fake.advance(1)
        assertEquals("sidebar: Sculk\n  Online: 3", fake.snapshot())
    }

    @Test
    fun `sidebar numbers show fixed text where a line has one and the styled score number elsewhere`() {
        val fake = FakeHud(
            hud {
                sidebar(
                    "Stats",
                    listOf(SidebarLine("Kills", "<gold>5"), SidebarLine("Rank")),
                    numberStyle = Style.style(NamedTextColor.RED),
                )
            },
            player,
        )
        assertEquals("sidebar: Stats\n  Kills | 5\n  Rank | 1", fake.snapshot())
        assertEquals(
            "sidebar: Stats\n  Kills | 5\n  Rank",
            FakeHud(hud { sidebar("Stats", listOf(SidebarLine("Kills", "5"), SidebarLine("Rank"))) }, player).snapshot(),
            "without a style a line with no text of its own shows no number",
        )
    }

    @Test
    fun `centred and right-aligned sidebar lines are padded with spaces to the widest line`() {
        // "MMMMMMMM" is 48 pixels and "ii" 4, so the right edge needs 44 pixels: eleven spaces.
        val right = FakeHud(hud { sidebar("T", listOf(SidebarLine("MMMMMMMM"), SidebarLine("ii")), align = SidebarAlign.RIGHT) }, player)
        assertEquals("sidebar: T\n  MMMMMMMM\n  ${" ".repeat(11)}ii", right.snapshot())
        // Centring needs 22 pixels: two bold spaces and three plain ones.
        val centre = FakeHud(hud { sidebar("T", listOf(SidebarLine("MMMMMMMM"), SidebarLine("ii")), align = SidebarAlign.CENTER) }, player)
        assertEquals("sidebar: T\n  MMMMMMMM\n  ${" ".repeat(5)}ii", centre.snapshot())
    }

    @Test
    fun `an animation shows its frames in turn and loops`() {
        val fake = FakeHud(
            hud {
                animation("spin", 5, "<primary>|", "/", "-")
                sidebar("<spin> Sculk", "Static")
                tabList("Header", "Footer")
            },
            player,
        )
        assertEquals("| Sculk", fake.snapshot().lines()[1].removePrefix("sidebar: "))
        fake.advance(4)
        assertEquals("| Sculk", fake.snapshot().lines()[1].removePrefix("sidebar: "))
        fake.advance(1)
        assertEquals("/ Sculk", fake.snapshot().lines()[1].removePrefix("sidebar: "))
        fake.advance(10)
        assertEquals("| Sculk", fake.snapshot().lines()[1].removePrefix("sidebar: "), "the frames loop")
    }

    @Test
    fun `the clock redraws a surface on its interval and checks conditions`() {
        var left = 10
        var shown = true
        val fake = FakeHud(
            hud {
                bar("timer", "Left", progress = { left / 10f }, update = Update.Every(20))
                actionBar("Hello", showWhen = { shown })
            },
            player,
        )
        assertEquals("Hello", fake.snapshot().lines().first().removePrefix("action bar: "))
        left = 5
        shown = false
        fake.advance(20)
        assertEquals("bar timer: Left (0.5, PURPLE, PROGRESS)", fake.snapshot())
        assertNull(fake.actionBar)
        fake.close()
        assertEquals("", fake.snapshot())
    }
}
