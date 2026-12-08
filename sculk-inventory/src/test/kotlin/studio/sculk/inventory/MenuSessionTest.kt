package studio.sculk.inventory

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import org.bukkit.Material
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.inventory.InventoryClickEvent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.WrongContextException
import studio.sculk.item.item

/** Menus driven through the real listeners by a [FakeServer]: what a click can and cannot make happen. */
class MenuSessionTest {
    private val server = FakeServer.start()
    private val scope = server.scope("menus-test")
    private val menus = Menus(server.plugin, server.tasks, scope).apply { icon = { _, _, _ -> null } }
    private val steve = server.player("Steve")
    private val gem = item(Material.EMERALD)
    private val pane = item(Material.GRAY_STAINED_GLASS_PANE)

    @AfterEach
    fun stop() {
        if (!scope.isClosed) scope.close()
        server.tick()
        server.close()
    }

    @Test
    fun `in development mode a menu drawn off its player's thread is refused before the view is touched`() {
        val checked = Menus(server.plugin, server.tasks, scope, development = true).apply { icon = { _, _, _ -> null } }
        val session = checked.open(steve.player, claimMenu(mutableListOf()), 0)
        server.owned = false
        val refused = assertThrows<WrongContextException> { session.show() }
        assertTrue(refused.message.orEmpty().contains("Steve's own thread"), refused.message)
        server.owned = true
    }

    @Test
    fun `outside development mode Sculk trusts its own hops and does not check`() {
        val session = menus.open(steve.player, claimMenu(mutableListOf()), 0)
        server.owned = false
        session.show()
        server.owned = true
    }

    private fun claimMenu(claims: MutableList<Int>) = menu<Int>(MenuLayout.chest(1)) {
        title { state -> "Claimed $state" }
        render { state ->
            if (state == 0) {
                slot(0, gem) {
                    claims += state
                    update { it + 1 }
                }
            } else {
                slot(0, pane)
            }
        }
    }

    @Test
    fun `a second click in the tick a title change is pending runs the new render's handlers`() {
        val claims = mutableListOf<Int>()
        menus.open(steve.player, claimMenu(claims), 0)
        steve.click(0)
        steve.click(0)
        assertEquals(listOf(0), claims)
        server.tick()
        assertEquals(1, steve.menu?.session?.state)
        steve.click(0)
        assertEquals(listOf(0), claims)
    }

    @Test
    fun `clicks stay cancelled until a menu closed from another thread has closed`() {
        val claims = mutableListOf<Int>()
        menus.open(steve.player, claimMenu(claims), 0)
        server.owned = false
        scope.close()
        val click = steve.click(0)
        assertTrue(click.isCancelled, "a click in the tick before the close must stay cancelled")
        assertEquals(emptyList<Int>(), claims)
        server.tick()
        assertEquals(null, steve.menu)
        assertTrue(InventoryClickEvent.getHandlerList().registeredListeners.none { it.plugin === server.plugin })
    }

    @Test
    @OptIn(SculkExperimental::class)
    fun `work a click launches runs on the player's thread, outlives the menu closing and ends when the player leaves`() {
        val waiting = CompletableDeferred<Unit>()
        var job: Job? = null
        var ranOwned = false
        val menu = menu<Int>(MenuLayout.chest(1)) {
            render {
                slot(0, gem) {
                    job = launch {
                        ranOwned = server.owned
                        waiting.await()
                    }
                }
            }
        }
        menus.open(steve.player, menu, 0)
        steve.click(0)
        server.tick()
        val launched = checkNotNull(job)
        assertTrue(ranOwned)
        steve.player.closeInventory()
        server.tick()
        assertTrue(launched.isActive, "closing the menu leaves the work running, so it can ask and reopen")
        steve.quit()
        assertTrue(launched.isCancelled)
    }

    @Test
    fun `a disabling plugin whose tasks are refused still empties every menu and lets the rest close`() {
        val alex = server.player("Alex")
        menus.open(steve.player, claimMenu(mutableListOf()), 0)
        menus.open(alex.player, claimMenu(mutableListOf()), 0)
        val inventories = listOf(steve, alex).map { checkNotNull(it.menu).contents }
        server.owned = false
        server.refusing = true
        scope.close()
        inventories.forEach { inventory -> assertTrue((0 until inventory.size).all { inventory.getItem(it) == null }) }
        assertEquals(1, server.logged.count { it.startsWith("WARNING") && it.contains("could not reach") }, "${server.logged}")
        assertTrue(InventoryClickEvent.getHandlerList().registeredListeners.none { it.plugin === server.plugin })
    }

    @Test
    @OptIn(SculkExperimental::class)
    fun `a prompt opened without asking needs onAnswer, which ask returns instead`() {
        assertThrows<IllegalArgumentException> { menus.prompt(steve.player, textPrompt("Name") {}) }
        assertThrows<IllegalArgumentException> { menus.sign(steve.player, signPrompt {}) }
    }

    @Test
    fun `prompts asked for while the plugin disables are dropped without throwing`() {
        server.refusing = true
        menus.prompt(steve.player, textPrompt("Name") { onAnswer { _, _ -> } })
        menus.prompt(steve.player, textPrompt("Again") { onAnswer { _, _ -> } })
        server.tick()
        assertEquals(null, steve.menu)
        assertEquals(1, server.logged.count { it.contains("could not reach") }, "${server.logged}")
    }

    @Test
    fun `a plugin that un-cancels a menu click later does not unlock the menu`() {
        val unlocker = object : Listener {
            @EventHandler(priority = EventPriority.HIGH)
            fun onClick(event: InventoryClickEvent) {
                event.isCancelled = false
            }
        }
        server.listen(unlocker)
        menus.open(steve.player, claimMenu(mutableListOf()), 0)
        assertTrue(steve.click(0).isCancelled)
        assertTrue(steve.click(steve.player.openInventory.topInventory.size + 3).isCancelled)
        assertTrue(server.logged.any { it.contains("un-cancelled") }, "${server.logged}")
    }

    @Test
    fun `opening a menu from a click handler waits for the next tick`() {
        val next = menu<Unit>(MenuLayout.chest(1)) { title("Next") }
        var during: Any? = null
        val first = menu<Unit>(MenuLayout.chest(1)) {
            render {
                slot(0, gem) {
                    menus.open(player, next, Unit)
                    during = steve.menu?.session
                }
            }
        }
        val session = menus.open(steve.player, first, Unit)
        steve.click(0)
        assertSame(session, during)
        server.tick()
        assertFalse(session.isOpen)
        assertTrue(steve.menu?.session !== session)
    }

    @Test
    fun `a menu whose next menu was refused keeps running its handlers`() {
        val next = menu<Unit>(MenuLayout.chest(1)) { title("Next") }
        var clicks = 0
        val first = menu<Unit>(MenuLayout.chest(1)) {
            render {
                slot(0, gem) {
                    clicks++
                    open(next, Unit)
                }
            }
        }
        val session = menus.open(steve.player, first, Unit)
        steve.click(0)
        steve.openRefused = true
        server.tick()
        assertTrue(session.isOpen)
        steve.click(0)
        assertEquals(2, clicks)
    }

    @Test
    fun `a refresh rewrites every drawn slot and empties the slots the render no longer draws`() {
        val shown = mutableListOf(0, 1, 2)
        val list = menu<Unit>(MenuLayout.chest(1)) { render { shown.forEach { slot(it, gem) } } }
        val session = menus.open(steve.player, list, Unit)
        val inventory = server.inventories.single()
        val before = inventory.writes
        shown.remove(2)
        session.refresh()
        assertEquals(3, inventory.writes - before, "two slots rebuilt and one emptied")
        assertEquals(setOf(0, 1), session.shown.keys)
    }

    @Test
    fun `a second viewer's clicks on a player's menu are refused and run nothing`() {
        val claims = mutableListOf<Int>()
        menus.open(steve.player, claimMenu(claims), 0)
        val staff = server.player("Staff")
        val click = steve.click(0, by = staff)
        assertTrue(click.isCancelled)
        assertEquals(emptyList<Int>(), claims)
    }
}
