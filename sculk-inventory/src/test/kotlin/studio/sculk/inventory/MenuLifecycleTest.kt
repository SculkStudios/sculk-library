@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.inventory

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.Material
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.item.item

/** A session's life through the real listeners of a [FakeServer]: how it ends, how it ticks, and how its clicks are guarded. */
class MenuLifecycleTest {
    private val server = FakeServer.start()
    private val scope = server.scope("menu-lifecycle")
    private val menus = Menus(server.plugin, server.tasks, scope).apply { icon = { _, _, _ -> null } }
    private val steve = server.player("Steve")
    private val gem = item(Material.EMERALD)
    private val left = mutableListOf<Pair<Int, MenuLeaveReason>>()

    @AfterEach
    fun stop() {
        if (!scope.isClosed) scope.close()
        server.tick()
        server.close()
    }

    private val other = menu(MenuLayout.chest(1)) { render { } }

    private val tracked = menu<Int>(MenuLayout.chest(1)) {
        title("Count <count>") { mapOf("count" to it) }
        render {
            slot(0, gem) { show(other) }
            slot(1, gem) { update { it + 1 } }
            slot(2, gem) { close() }
        }
        onLeave { state, _, reason -> left += state to reason }
    }

    @Test
    fun `a view the player closes is left once, as closed`() {
        menus.show(steve.player, tracked, 0)
        server.tick()
        steve.player.closeInventory()
        server.tick()
        assertEquals(listOf(0 to MenuLeaveReason.CLOSED), left)
    }

    @Test
    fun `a view a click replaces is left once, as replaced, and the menu after it is not`() {
        menus.show(steve.player, tracked, 0)
        server.tick()
        steve.click(0)
        steve.click(0)
        server.tick()
        assertEquals(listOf(0 to MenuLeaveReason.REPLACED), left)
        assertSame(other, steve.menu?.session?.spec)
    }

    @Test
    fun `a new title reopens the view without leaving it`() {
        menus.show(steve.player, tracked, 0)
        server.tick()
        steve.click(1)
        server.tick()
        assertEquals(1, steve.menu?.session?.state)
        assertEquals(emptyList<Pair<Int, MenuLeaveReason>>(), left)
        steve.click(2)
        server.tick()
        assertEquals(listOf(1 to MenuLeaveReason.CLOSED), left)
    }

    @Test
    fun `a player who leaves leaves the view once, as left`() {
        menus.show(steve.player, tracked, 0)
        server.tick()
        steve.quit()
        server.tick()
        assertEquals(listOf(0 to MenuLeaveReason.LEFT), left)
    }

    @Test
    fun `the runtime closing ends every view once, as shut down`() {
        menus.show(steve.player, tracked, 0)
        server.tick()
        scope.close()
        server.tick()
        assertEquals(listOf(0 to MenuLeaveReason.SHUT_DOWN), left)
    }

    @Test
    fun `a view another plugin refuses to open is still left once, as closed`() {
        steve.openRefused = true
        menus.show(steve.player, tracked, 0)
        server.tick()
        assertEquals(listOf(0 to MenuLeaveReason.CLOSED), left)
    }

    @Test
    fun `a view the player leaves before it opens is still left once, as left`() {
        ClickDispatch.during { menus.show(steve.player, tracked, 0) }
        steve.quit()
        server.tick()
        assertEquals(listOf(0 to MenuLeaveReason.LEFT), left)
    }

    @Test
    fun `a view whose opening the platform refuses is still left once, as shut down`() {
        server.refusing = true
        try {
            ClickDispatch.during { menus.show(steve.player, tracked, 0) }
        } finally {
            server.refusing = false
        }
        server.tick()
        assertEquals(listOf(0 to MenuLeaveReason.SHUT_DOWN), left)
    }

    @Test
    fun `a view whose opening throws is still left once, as closed, and its session ends`() {
        val broken = menu<Int>(MenuLayout.chest(1)) {
            render { error("the shop's stock is not loaded") }
            onLeave { state, _, reason -> left += state to reason }
        }
        ClickDispatch.during { menus.show(steve.player, broken, 0) }
        server.tick()
        assertEquals(listOf(0 to MenuLeaveReason.CLOSED), left)
        assertEquals(emptyList<MenuSession<*>>(), menus.sessions(steve.id))
        assertEquals(null, steve.menu)
    }

    @Test
    fun `the sessions of a player name the menu each shows`() {
        val session = menus.show(steve.player, tracked, 0)
        server.tick()
        assertEquals(listOf(session), menus.sessions(steve.id))
        assertSame(tracked, session.spec)
        assertEquals(emptyList<MenuSession<*>>(), menus.sessions(server.player("Alex").id))
    }

    @Test
    fun `a tick hook runs once per tick and its update is that tick's only draw`() {
        val ticked = mutableListOf<Long>()
        var renders = 0
        val clock = menu<Int>(MenuLayout.chest(1)) {
            tickEvery { if (it < 3) 1 else 0 }
            onTick {
                ticked += ticks
                update { it + 1 }
            }
            render { renders++ }
        }
        menus.show(steve.player, clock, 0)
        server.tick()
        assertEquals(listOf(1L, 2L, 3L), ticked, "the interval fell to zero at three, and the loop stopped")
        assertEquals(0, server.pending)
        assertEquals(1 + 3, renders, "the opening draw, then one per tick")
        assertEquals(3, steve.menu?.session?.state)
    }

    @Test
    fun `a layout that changes with the state reopens the view in the new size and refuses clicks until it does`() {
        val clicks = mutableListOf<Int>()
        val growing = menu<Int>(MenuLayout.chest(1)) {
            layout { MenuLayout.chest(it) }
            render { rows ->
                slot(0, gem) {
                    clicks += rows
                    update { it + 1 }
                }
            }
        }
        menus.show(steve.player, growing, 1)
        server.tick()
        steve.click(0)
        steve.click(0)
        assertEquals(listOf(1), clicks, "the second click found the window waiting to reopen")
        server.tick()
        assertEquals(18, server.inventories.last().size)
        steve.click(0)
        assertEquals(listOf(1, 2), clicks)
    }

    @Test
    fun `two clicks in one tick never both start an exclusive purchase`() {
        var bought = 0
        val paid = CompletableDeferred<Unit>()
        val shop = menu<Int>(MenuLayout.chest(1)) {
            render {
                slot(0, gem) {
                    launchExclusive {
                        paid.await()
                        bought++
                    }
                }
            }
        }
        menus.show(steve.player, shop, 0)
        server.tick()
        steve.click(0)
        steve.click(0)
        server.tick()
        steve.click(0)
        paid.complete(Unit)
        server.tick()
        assertEquals(1, bought, "three clicks while the purchase ran bought once")
        steve.click(0)
        server.tick()
        assertEquals(2, bought)
    }

    @Test
    fun `a player who leaves mid-purchase has the guarded work cancelled with them`() {
        val never = CompletableDeferred<Unit>()
        var job: Job? = null
        val shop = menu<Int>(MenuLayout.chest(1)) {
            render { slot(0, gem) { job = launchExclusive { never.await() } } }
        }
        menus.show(steve.player, shop, 0)
        server.tick()
        steve.click(0)
        server.tick()
        val running = checkNotNull(job)
        steve.quit()
        server.tick()
        assertTrue(running.isCancelled)
    }

    @Test
    fun `a title's and an item's own values win over the menu's placeholders, in a chest and in a form`() {
        val stall = menu<String>(MenuLayout.chest(1)) {
            title("<site> of <owner>") { mapOf("site" to it) }
            formBody("At <site>, <owner>") { mapOf("site" to it) }
            placeholders { text.placeholders(mapOf("site" to "Shared", "owner" to "Alex")) }
            render {
                val offer = item(Material.PAPER) {
                    name = "<item> by <owner>"
                    value("item", Component.text("Map", NamedTextColor.GOLD))
                }
                slot(0, offer.with { value("owner", "Sam") }) { close() }
                slot(1, offer) { close() }
            }
        }
        val plain = PlainTextComponentSerializer.plainText()
        menus.show(steve.player, stall, "Local")
        server.tick()
        assertEquals("Local of Alex", server.inventories.last().title?.let(plain::serialize))
        val asked = mutableListOf<MenuForm>()
        menus.showAsForm(steve.player, stall, "Local") { form ->
            asked += form
            null
        }
        server.tick()
        val form = asked.single()
        assertEquals("Local of Alex", plain.serialize(form.title))
        assertEquals("At Local, Alex", form.body?.let(plain::serialize))
        assertEquals(listOf("Map by Sam", "Map by Alex"), form.buttons.map(plain::serialize))
        fun colours(part: Component): List<TextColor> = listOfNotNull(part.color()) + part.children().flatMap(::colours)
        assertEquals(
            listOf(NamedTextColor.GOLD, NamedTextColor.GOLD),
            form.buttons.flatMap(::colours),
            "a component value keeps its colour",
        )
    }

    @Test
    fun `a menu shown as forms runs the chosen button's handler and shows the state or menu it led to`() {
        val asked = mutableListOf<MenuForm>()
        val answers = ArrayDeque(listOf(0, 0, 1))
        val shop = menu<Int>(MenuLayout.chest(1)) {
            title("Coins <coins>") { mapOf("coins" to it) }
            formBody("You have <coins> coins.") { mapOf("coins" to it) }
            render {
                slot(4, gem) { show(other) }
                val earn = item(Material.GOLD_INGOT) {
                    name = "Earn"
                    lore("", "One more coin")
                }
                slot(2, earn) { update { it + 1 } }
                slot(8, gem)
            }
        }
        menus.showAsForm(steve.player, shop, 5) { form ->
            asked += form
            answers.removeFirstOrNull()
        }
        server.tick()
        val plain = PlainTextComponentSerializer.plainText()
        assertEquals(listOf("Coins 5", "Coins 6", "Coins 7"), asked.map { plain.serialize(it.title) })
        assertEquals("You have 7 coins.", asked.last().body?.let(plain::serialize))
        assertEquals(listOf("Earn\nOne more coin", "emerald"), asked.first().buttons.map(plain::serialize), "slot order, clickable only")
        assertEquals(3, asked.size, "the third answer moved to a menu with no buttons, which ends the form")
        assertEquals(null, steve.menu, "no chest opened")
    }
}
