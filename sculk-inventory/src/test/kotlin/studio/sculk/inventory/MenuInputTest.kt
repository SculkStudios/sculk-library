@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import net.kyori.adventure.text.Component
import org.bukkit.Material
import org.bukkit.damage.DamageSource
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryAction
import org.bukkit.event.inventory.InventoryClickEvent
import org.bukkit.event.inventory.InventoryCloseEvent
import org.bukkit.event.inventory.InventoryDragEvent
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.item

/** Input slots driven through the real listeners: every route in and out, and that the items always go back. */
class MenuInputTest {
    private val server = FakeServer.start()
    private val scope = server.scope("menu-inputs")
    private val menus = Menus(server.plugin, server.tasks, scope).apply { icon = { _, _, _ -> null } }
    private val steve = server.player("Steve")
    private val changes = mutableListOf<List<ItemStack>>()
    private lateinit var deposit: MenuInput

    // A one-row chest: slots 0 and 1 take emeralds, 16 at most each; slot 8 is a sell button.
    private val sell = menu<Int>(MenuLayout.chest(1)) {
        title("Sold <sold>") { mapOf("sold" to it) }
        deposit = input(listOf(0, 1), accepts = { it.type == Material.EMERALD }, max = 16) { changes += items(deposit) }
        render { sold ->
            slot(8, item(Material.GOLD_INGOT)) { update { sold + take(deposit).sumOf { it.amount } } }
            fill(item(Material.GRAY_STAINED_GLASS_PANE))
        }
    }

    @AfterEach
    fun stop() {
        if (!scope.isClosed) scope.close()
        server.tick()
        server.close()
    }

    private fun open(): MenuSession<Int> = menus.show(steve.player, sell, 0).also { server.tick() }

    private fun held(): Map<Int, ItemStack> = steve.own.slots.filterValues { it != null }.mapValues { it.value as ItemStack }

    // Raw slots below a one-row menu: 9 to 35 are storage 9 to 35, 36 to 44 the hotbar.
    private fun hotbarRaw(index: Int) = 36 + index

    @Test
    fun `a left click with emeralds on the cursor puts them in and the client's own move never happens`() {
        val session = open()
        steve.cursor = stack(Material.EMERALD, 20)
        val event = steve.click(0)
        assertTrue(event.isCancelled)
        assertEquals(listOf(stack(Material.EMERALD, 16)), session.items(deposit))
        assertEquals(stack(Material.EMERALD, 4), steve.cursor)
        assertEquals(stack(Material.EMERALD, 16), steve.menu?.contents?.getItem(0), "the window shows what the input holds")
        assertEquals(listOf(listOf(stack(Material.EMERALD, 16))), changes)
    }

    @Test
    fun `shift-click from the player's inventory fills the inputs and nothing else in the menu`() {
        val session = open()
        steve.own.slots[2] = stack(Material.EMERALD, 40)
        steve.click(hotbarRaw(2), ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY)
        assertEquals(listOf(stack(Material.EMERALD, 16), stack(Material.EMERALD, 16)), session.items(deposit))
        assertEquals(stack(Material.EMERALD, 8), steve.own.slots[2])
        assertEquals(Material.GRAY_STAINED_GLASS_PANE, session.shown[2]?.type, "a pane slot stays a pane")
    }

    @Test
    fun `items the input refuses never enter by any route`() {
        val session = open()
        steve.own.slots[2] = stack(Material.DIRT, 5)
        steve.cursor = stack(Material.DIRT, 5)
        steve.click(0)
        steve.click(0, ClickType.RIGHT)
        steve.click(0, ClickType.NUMBER_KEY, InventoryAction.HOTBAR_SWAP, hotbar = 2)
        steve.click(hotbarRaw(2), ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY)
        val drag = steve.drag(
            mapOf(0 to stack(Material.DIRT, 2), 1 to stack(Material.DIRT, 2)),
            stack(Material.DIRT, 5),
            stack(Material.DIRT, 1),
        )
        assertTrue(drag.isCancelled)
        assertTrue(session.items(deposit).isEmpty())
        assertEquals(stack(Material.DIRT, 5), steve.cursor)
        assertEquals(stack(Material.DIRT, 5), steve.own.slots[2])
    }

    @Test
    fun `a button slot stays locked in a menu with inputs`() {
        open()
        steve.cursor = stack(Material.EMERALD, 3)
        val onButton = steve.click(3)
        val double = steve.click(0, ClickType.DOUBLE_CLICK, InventoryAction.COLLECT_TO_CURSOR)
        val collect = steve.click(hotbarRaw(0), ClickType.DOUBLE_CLICK, InventoryAction.COLLECT_TO_CURSOR)
        val drag = steve.drag(
            mapOf(0 to stack(Material.EMERALD, 1), 3 to stack(Material.EMERALD, 1)),
            stack(Material.EMERALD, 3),
            stack(Material.EMERALD, 1),
        )
        assertTrue(onButton.isCancelled && double.isCancelled && collect.isCancelled && drag.isCancelled)
        assertEquals(stack(Material.EMERALD, 3), steve.cursor)
    }

    @Test
    fun `a checked drag over input slots goes ahead and the session keeps what it leaves`() {
        val session = open()
        val drag = steve.drag(
            mapOf(0 to stack(Material.EMERALD, 4), 1 to stack(Material.EMERALD, 4)),
            stack(Material.EMERALD, 9),
            stack(Material.EMERALD, 1),
        )
        assertFalse(drag.isCancelled)
        assertEquals(listOf(stack(Material.EMERALD, 4), stack(Material.EMERALD, 4)), session.items(deposit))
        val over = steve.drag(mapOf(0 to stack(Material.EMERALD, 20)), stack(Material.EMERALD, 16), null)
        assertTrue(over.isCancelled, "20 is over the cap")
    }

    @Test
    fun `a drag another plugin un-cancels is cancelled again and never kept`() {
        server.listen(
            object : Listener {
                @EventHandler(priority = EventPriority.HIGH)
                fun allow(event: InventoryDragEvent) {
                    event.isCancelled = false
                }
            },
        )
        val session = open()
        val drag = steve.drag(mapOf(0 to stack(Material.DIRT, 1)), stack(Material.DIRT, 2), stack(Material.DIRT, 1))
        assertTrue(drag.isCancelled)
        assertTrue(session.items(deposit).isEmpty())
    }

    @Test
    fun `an input click another plugin un-cancels stays cancelled, so vanilla never moves the items a second time`() {
        server.listen(
            object : Listener {
                @EventHandler(priority = EventPriority.HIGH)
                fun allow(event: InventoryClickEvent) {
                    event.isCancelled = false
                }
            },
        )
        val session = open()
        steve.cursor = stack(Material.EMERALD, 2)
        assertTrue(steve.click(0).isCancelled)
        assertEquals(listOf(stack(Material.EMERALD, 2)), session.items(deposit))
    }

    @Test
    fun `a sell button takes the items and they are not given back on close`() {
        val session = open()
        steve.cursor = stack(Material.EMERALD, 10)
        steve.click(0)
        steve.click(8)
        assertEquals(10, session.state)
        assertNull(steve.menu?.contents?.getItem(0))
        steve.player.closeInventory()
        assertTrue(held().isEmpty())
        assertTrue(server.dropped.isEmpty())
    }

    @Test
    fun `closing gives back what the inputs hold, and what does not fit drops at the player's feet`() {
        open()
        steve.cursor = stack(Material.EMERALD, 16)
        steve.click(0)
        steve.cursor = stack(Material.EMERALD, 16, tag = "named")
        steve.click(1)
        steve.cursor = null
        // Every slot is full but one with room for 6 emeralds.
        (0 until 36).forEach { steve.own.slots[it] = stack(Material.STONE, 64) }
        steve.own.slots[4] = stack(Material.EMERALD, 58)
        steve.player.closeInventory()
        assertEquals(stack(Material.EMERALD, 64), steve.own.slots[4])
        assertEquals(listOf(stack(Material.EMERALD, 10), stack(Material.EMERALD, 16, tag = "named")), server.dropped)
    }

    @Test
    fun `leaving gives the items back before the player's data is saved`() {
        open()
        steve.cursor = stack(Material.EMERALD, 7)
        steve.click(0)
        steve.quit()
        assertEquals(listOf(stack(Material.EMERALD, 7)), held().values.toList())
    }

    @Test
    fun `the runtime closing gives the items back`() {
        open()
        steve.cursor = stack(Material.EMERALD, 7)
        steve.click(1)
        scope.close()
        server.tick()
        assertEquals(listOf(stack(Material.EMERALD, 7)), held().values.toList())
        assertTrue(menus.open.isEmpty())
    }

    @Test
    fun `a plugin disabling, when the platform refuses the hop, still gives the items back and empties the window`() {
        open()
        steve.cursor = stack(Material.EMERALD, 7)
        steve.click(1)
        val window = checkNotNull(steve.menu).contents
        server.refusing = true
        scope.close()
        assertEquals(listOf(stack(Material.EMERALD, 7)), held().values.toList())
        assertNull(window.getItem(1))
        server.refusing = false
    }

    @Test
    fun `a plugin disabling, whose listeners no longer hear the close, still gives the items back`() {
        val session = open()
        steve.cursor = stack(Material.EMERALD, 7)
        steve.click(1)
        val window = checkNotNull(steve.menu).contents
        server.disabling = true
        scope.close()
        server.tick()
        assertEquals(listOf(stack(Material.EMERALD, 7)), held().values.toList())
        assertNull(window.getItem(1))
        assertFalse(session.isOpen)
        assertTrue(menus.open.isEmpty())
    }

    @Test
    fun `a title change reopens the window with the inputs and leaves no copy in the old one`() {
        val session = open()
        val old = checkNotNull(steve.menu).contents
        steve.cursor = stack(Material.EMERALD, 5)
        steve.click(0)
        steve.click(8)
        steve.cursor = stack(Material.EMERALD, 3)
        steve.click(1)
        session.update { it + 1 }
        server.tick()
        val now = checkNotNull(steve.menu).contents
        assertTrue(now !== old)
        assertNull(old.getItem(1))
        assertEquals(stack(Material.EMERALD, 3), now.getItem(1))
        assertEquals(listOf(stack(Material.EMERALD, 3)), session.items(deposit))
    }

    @Test
    fun `a render that throws as the menu retitles leaves the window and its inputs, which still go back`() {
        var broken = false
        val fragile = fragileMenu { if (broken) error("the stock is not loaded") }
        val session = openWithFive(fragile)
        session.update { it + 1 }
        broken = true
        server.tick()
        assertTrue(session.isOpen)
        assertEquals(stack(Material.EMERALD, 5), steve.menu?.contents?.getItem(0))
        steve.player.closeInventory()
        server.tick()
        assertEquals(listOf(stack(Material.EMERALD, 5)), held().values.toList())
        assertEquals(listOf(MenuLeaveReason.CLOSED), left)
    }

    @Test
    fun `a new window that cannot be filled ends the menu once and gives its inputs back`() {
        val session = openWithFive(fragileMenu {})
        session.update { it + 1 }
        menus.icon = { _, _, _ -> error("the icon cannot be built") }
        server.tick()
        assertFalse(session.isOpen)
        assertNull(steve.menu)
        steve.quit()
        assertEquals(listOf(stack(Material.EMERALD, 5)), held().values.toList())
        assertEquals(listOf(MenuLeaveReason.CLOSED), left)
        assertEquals(emptyList<MenuSession<*>>(), menus.sessions(steve.id))
    }

    @Test
    fun `a new window that cannot be created leaves the old one showing what its inputs hold`() {
        val session = openWithFive(fragileMenu {})
        session.update { it + 1 }
        server.uncreatable = true
        server.tick()
        assertTrue(session.isOpen)
        assertEquals(stack(Material.EMERALD, 5), steve.menu?.contents?.getItem(0))
        assertEquals(listOf(stack(Material.EMERALD, 5)), session.items(deposit))
    }

    @Test
    fun `a menu whose own code opens something else while it reopens has ended and stays away`() {
        fun replaced(arm: (() -> Unit) -> Unit, session: MenuSession<Int>) {
            left.clear()
            steve.own.slots.clear()
            val chest = FakeServer.FakeInventory(null, 9).inventory
            session.update { it + 1 }
            arm { steve.player.openInventory(chest) }
            server.tick()
            assertFalse(session.isOpen)
            assertSame(chest, steve.view.topInventory)
            assertEquals(listOf(stack(Material.EMERALD, 5)), held().values.toList())
            assertEquals(1, left.size)
            assertEquals(emptyList<MenuSession<*>>(), menus.sessions(steve.id))
            steve.player.closeInventory()
        }
        var once: (() -> Unit)? = null

        fun runOnce() = once?.let {
            once = null
            it()
        }
        replaced({ once = it }, openWithFive(fragileMenu { runOnce() }))

        val built = openWithFive(fragileMenu {})
        menus.icon = { _, _, _ ->
            runOnce()
            null
        }
        replaced({ once = it }, built)
    }

    @Test
    fun `a second viewer closing their own view leaves the player's menu and deposits alone`() {
        val session = openWithFive(fragileMenu {})
        val staff = server.player("Staff")
        server.fire(InventoryCloseEvent(staff.view(checkNotNull(steve.menu).contents), InventoryCloseEvent.Reason.PLAYER))
        assertTrue(session.isOpen)
        assertEquals(listOf(stack(Material.EMERALD, 5)), session.items(deposit))
        assertEquals(emptyList<MenuLeaveReason>(), left)
    }

    @Test
    fun `a player who dies drops what the inputs hold, unless they keep their inventory`() {
        openWithFive(fragileMenu {})
        server.fire(InventoryCloseEvent(steve.view(checkNotNull(steve.menu).contents), InventoryCloseEvent.Reason.DEATH))
        assertEquals(listOf(stack(Material.EMERALD, 5)), server.dropped)
        assertTrue(held().isEmpty())

        openWithFive(fragileMenu {})
        server.fire(death(steve, keepInventory = true))
        server.fire(InventoryCloseEvent(steve.view(checkNotNull(steve.menu).contents), InventoryCloseEvent.Reason.DEATH))
        assertEquals(1, server.dropped.size)
        assertEquals(listOf(stack(Material.EMERALD, 5)), held().values.toList())
    }

    @Test
    fun `a second viewer who dies says nothing about what the player keeps`() {
        openWithFive(fragileMenu {})
        val staff = server.player("Staff")
        staff.player.openInventory(checkNotNull(steve.menu).contents)
        server.fire(death(steve, keepInventory = false))
        server.fire(death(staff, keepInventory = true))
        server.fire(InventoryCloseEvent(steve.view(checkNotNull(steve.menu).contents), InventoryCloseEvent.Reason.DEATH))
        assertEquals(listOf(stack(Material.EMERALD, 5)), server.dropped)
        assertTrue(held().isEmpty())
    }

    private fun death(of: FakeServer.FakePlayer, keepInventory: Boolean): PlayerDeathEvent {
        val source = FakeServer.fake(DamageSource::class.java) { _, _ -> null }
        return PlayerDeathEvent(of.player, source, mutableListOf(), 0, Component.empty()).apply { this.keepInventory = keepInventory }
    }

    private val left = mutableListOf<MenuLeaveReason>()

    private fun fragileMenu(drawing: () -> Unit) = menu<Int>(MenuLayout.chest(1)) {
        title("Sold <sold>") { mapOf("sold" to it) }
        deposit = input(0)
        render {
            drawing()
            slot(8, item(Material.GOLD_INGOT))
        }
        onLeave { _, _, reason -> left += reason }
    }

    private fun openWithFive(spec: MenuSpec<Int>): MenuSession<Int> = menus.show(steve.player, spec, 0).also {
        server.tick()
        steve.cursor = stack(Material.EMERALD, 5)
        steve.click(0)
    }

    @Test
    fun `an accepts check that throws refuses the item and is logged`() {
        val strict = menu<Unit>(MenuLayout.chest(1)) { input(0, accepts = { error("broken") }) }
        val session = menus.show(steve.player, strict, Unit)
        server.tick()
        steve.cursor = stack(Material.EMERALD, 1)
        steve.click(0)
        assertEquals(stack(Material.EMERALD, 1), steve.cursor)
        assertTrue(session.items(strict.inputs.single()).isEmpty())
        assertTrue(server.logged.any { "accepts check failed" in it }, "${server.logged}")
    }

    @Test
    fun `a render may not draw in an input slot and fill skips it`() {
        val drawn = menu<Unit>(MenuLayout.chest(1)) {
            input(0)
            render { fill(item(Material.STONE)) }
        }
        assertFalse(0 in drawn.draw(Unit).icons)
        val drawing = menu<Unit>(MenuLayout.chest(1)) {
            input(0)
            render { slot(0, item(Material.STONE)) }
        }
        assertThrows<IllegalArgumentException> { drawing.draw(Unit) }
    }

    @Test
    fun `inputs are declared once per slot within the layout and the cap`() {
        assertThrows<IllegalArgumentException> { menu<Unit>(MenuLayout.chest(1)) { input(9) } }
        assertThrows<IllegalArgumentException> {
            menu<Unit>(MenuLayout.chest(1)) {
                input(listOf(1, 2))
                input(2)
            }
        }
        assertThrows<IllegalArgumentException> { menu<Unit>(MenuLayout.chest(1)) { input(0, max = 0) } }
        val patterned = menu<Unit>(MenuLayout.chest(1)) {
            pattern("# # i i i i i # #")
            input('i')
        }
        assertEquals(listOf(2, 3, 4, 5, 6), patterned.inputs.single().slots)
    }
}
