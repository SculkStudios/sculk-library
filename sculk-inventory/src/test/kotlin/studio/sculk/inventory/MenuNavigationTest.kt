@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import kotlinx.coroutines.Dispatchers
import org.bukkit.Material
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.inventory.testing.FakeMenu
import studio.sculk.item.item
import studio.sculk.task.Answer

/** Back and forward through pushed menus, and the asking presets, driven through the real listeners. */
class MenuNavigationTest {
    private val server = FakeServer.start()
    private val scope = server.scope("menu-navigation")
    private val menus = Menus(server.plugin, server.tasks, scope).apply { icon = { _, _, _ -> null } }
    private val steve = server.player("Steve")
    private val asker = server.scope("asker")
    private val arrow = item(Material.ARROW)

    @AfterEach
    fun stop() {
        if (!scope.isClosed) scope.close()
        asker.close()
        server.tick()
        server.close()
    }

    // Slot 0 pushes the details of the item in the state; slot 8 is the back button where there is somewhere to go.
    private val details: MenuSpec<String> = menu<String>(MenuLayout.chest(1)) {
        title("Details of <name>") { mapOf("name" to it) }
        render { name ->
            slot(1, item(Material.PAPER)) { update { "$name+" } }
            slot(0, item(Material.BOOK)) { push(details, "$name/child") }
            backButton(8, arrow)
            forwardButton(7, arrow)
        }
    }

    private fun state(): Any? = steve.menu?.session?.state

    @Test
    fun `back reopens the menu a push left at the state it had, and forward returns`() {
        menus.open(steve.player, details, "root")
        server.tick()
        assertNull(menus.open.single().shown[8], "nothing to go back to")
        steve.click(1)
        steve.click(0)
        server.tick()
        assertEquals("root+/child", state())
        assertEquals(arrow, menus.open.single().shown[8])
        steve.click(8)
        server.tick()
        assertEquals("root+", state(), "back to the state it was left at")
        assertEquals(arrow, menus.open.single().shown[7])
        steve.click(7)
        server.tick()
        assertEquals("root+/child", state())
    }

    @Test
    fun `a menu opened without a push starts a fresh history`() {
        menus.open(steve.player, details, "root")
        server.tick()
        steve.click(0)
        server.tick()
        menus.open(steve.player, details, "other")
        server.tick()
        assertNull(menus.open.single().shown[8])
    }

    @Test
    fun `the fake menu follows pushes and back the same way`() {
        val root = FakeMenu(details, "root", steve.player)
        root.click(0)
        val child = root.next(details)
        assertEquals("root/child", child.state)
        assertTrue(8 in child.buttons)
        child.click(8)
        val back = child.next(details)
        assertEquals("root", back.state)
        assertTrue(7 in back.buttons)
        assertFalse(8 in back.buttons)
    }

    private fun <T> asking(ask: suspend () -> Answer<T>): () -> Answer<T>? {
        var answer: Answer<T>? = null
        asker.launch(Dispatchers.Unconfined) { answer = ask() }
        server.tick()
        return { answer }
    }

    @Test
    fun `confirm answers the button clicked, once however fast it is clicked`() {
        val answer = asking { menus.confirm(steve.player, "Sure?") }
        steve.click(11)
        steve.click(15)
        server.tick()
        assertEquals(Answer.Given(true), answer())
        assertTrue(menus.open.isEmpty())
    }

    @Test
    fun `closing a confirm cancels it, and leaving says so`() {
        val closed = asking { menus.confirm(steve.player, "Sure?") }
        steve.player.closeInventory()
        server.tick()
        assertEquals(Answer.Cancelled(Answer.Reason.CLOSED), closed())
        val left = asking { menus.confirm(steve.player, "Sure?") }
        steve.quit()
        server.tick()
        assertEquals(Answer.Cancelled(Answer.Reason.LEFT), left())
    }

    @Test
    fun `pickOne pages through the options and answers the one clicked`() {
        val options = (1..30).toList()
        val answer = asking { menus.pickOne(steve.player, "Pick", options, { item(Material.PAPER) { amount = it } }) { rows = 3 } }
        assertEquals(18, menus.open.single().shown.keys.count { it < 18 })
        steve.click(26)
        server.tick()
        steve.click(2)
        server.tick()
        assertEquals(Answer.Given(21), answer())
    }

    @Test
    fun `pickAmount moves within the range and answers the amount shown`() {
        val answer = asking { menus.pickAmount(steve.player, "How many?", 1..20, initial = 5) }
        steve.click(16) // +10
        steve.click(17) // +64, kept at 20
        steve.click(11) // -1
        steve.click(22)
        server.tick()
        assertEquals(Answer.Given(19), answer())
    }

    @Test
    fun `the runtime closing cancels an open preset`() {
        val answer = asking { menus.confirm(steve.player, "Sure?") }
        scope.close()
        server.tick()
        assertEquals(Answer.Cancelled(Answer.Reason.SHUT_DOWN), answer())
    }
}
