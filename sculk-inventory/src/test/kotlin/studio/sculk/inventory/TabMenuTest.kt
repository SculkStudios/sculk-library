@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.Material
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryAction
import org.bukkit.event.inventory.InventoryClickEvent
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.item

/** Tab menus driven through the real listeners by a [FakeServer]. */
class TabMenuTest {
    private val server = FakeServer.start()
    private val scope = server.scope("tabs-test")
    private val resolvers = mutableListOf<TagResolver>()
    private val menus = Menus(server.plugin, server.tasks, scope).apply {
        icon = { _, _, resolver ->
            resolvers += resolver
            null
        }
    }
    private val steve = server.player("Steve")
    private val pane = item(Material.GRAY_STAINED_GLASS_PANE)

    private data class Count(val value: Int = 0)

    private val bought = mutableListOf<String>()
    private val changes = mutableListOf<String>()

    @AfterEach
    fun stop() {
        if (!scope.isClosed) scope.close()
        server.tick()
        server.close()
    }

    private fun counter(material: Material, state: Count) = item(material) { amount = state.value + 1 }

    private fun shop(titleNamesTab: Boolean = false) = tabMenu<Count>(MenuLayout.chest(3)) {
        if (titleNamesTab) title("Shop <tab>") { state -> mapOf("tab" to state.selected) } else title("Shop")
        buttons(listOf(0, 1, 2))
        buttonFill = pane
        tab("weapons", Count()) {
            icon = item(Material.IRON_SWORD)
            selectedIcon = item(Material.DIAMOND_SWORD)
            render { state ->
                slot(10, counter(Material.IRON_SWORD, state)) {
                    bought += "sword at ${this.state.value}"
                    update { it.copy(value = it.value + 1) }
                }
                slot(13, pane)
                fill(item(Material.BLACK_STAINED_GLASS_PANE))
            }
        }
        tab("armour", Count()) {
            icon = item(Material.IRON_CHESTPLATE)
            render { state ->
                slot(10, counter(Material.IRON_CHESTPLATE, state)) {
                    bought += "chestplate at ${this.state.value}"
                    update { it.copy(value = it.value + 1) }
                }
                slot(13, pane)
                fill(item(Material.BLACK_STAINED_GLASS_PANE))
            }
        }
        tab("staff", Count()) {
            icon = item(Material.COMMAND_BLOCK)
            permission("shop.staff")
            render { slot(10, item(Material.BEDROCK)) { bought += "bedrock" } }
        }
        onTabChange { _, from, to -> changes += "$from>$to" }
    }

    private fun session() = checkNotNull(steve.menu).session

    @Test
    fun `switching tabs keeps the view open and writes only the slots that differ`() {
        val shop = shop()
        menus.open(steve.player, shop.menu, shop.start())
        val inventory = server.inventories.single()
        val before = inventory.writes
        steve.click(1)
        assertEquals("armour", (session().state as TabState<*>).selected)
        assertSame(inventory.inventory, steve.view.topInventory)
        // The weapons button loses its selected icon and the content slot changes; armour has no selected
        // icon, and the panes and the filler are equal in both tabs.
        assertEquals(2, inventory.writes - before)
        server.tick()
        assertEquals(1, server.inventories.size, "a tab switch with a fixed title must not reopen")
    }

    @Test
    fun `each tab keeps its own state while another tab shows`() {
        val shop = shop()
        menus.open(steve.player, shop.menu, shop.start())
        steve.click(10)
        steve.click(1)
        server.tick()
        steve.click(10)
        server.tick()
        steve.click(10)
        steve.click(0)
        server.tick()
        steve.click(10)
        assertEquals(listOf("sword at 0", "chestplate at 0", "chestplate at 1", "sword at 1"), bought)
        val state = session().state as TabState<*>
        assertEquals(Count(2), state.state("weapons"))
        assertEquals(Count(2), state.state("armour"))
        assertEquals(listOf("weapons>armour", "armour>weapons"), changes)
    }

    @Test
    fun `a tab the player may not see takes no button and opens for no click`() {
        val shop = shop()
        menus.open(steve.player, shop.menu, shop.start("staff"))
        val session = session()
        assertEquals(item(Material.DIAMOND_SWORD), session.shown[0], "a hidden selected tab falls back to the first usable one")
        assertEquals(pane, session.shown[2])
        steve.click(2)
        steve.click(10)
        assertEquals(listOf("sword at 0"), bought)
    }

    @Test
    fun `a permission taken away while the menu is open refuses that tab's button and content at the click`() {
        steve.permissions += "shop.staff"
        val shop = shop()
        menus.open(steve.player, shop.menu, shop.start())
        assertEquals(item(Material.COMMAND_BLOCK), session().shown[2])
        steve.click(2)
        server.tick()
        steve.permissions -= "shop.staff"
        assertTrue(steve.click(10).isCancelled)
        assertEquals(emptyList<String>(), bought, "content of a tab the player lost must not run")
        assertEquals(pane, session().shown[2], "the refused click redraws without the tab")
        assertEquals(item(Material.DIAMOND_SWORD), session().shown[0])
    }

    @Test
    fun `a disabled tab shows its disabled icon and does not switch`() {
        val locked = item(Material.BARRIER)
        val shop = tabMenu<Count>(MenuLayout.chest(1)) {
            buttons(listOf(0, 1))
            tab("open", Count()) { icon = pane }
            tab("closed", Count()) {
                icon = item(Material.CHEST)
                disabledIcon = locked
                enabledFor { false }
                render { slot(5, pane) { bought += "closed" } }
            }
        }
        menus.open(steve.player, shop.menu, shop.start("closed"))
        assertEquals(locked, session().shown[1])
        steve.click(1)
        steve.click(5)
        assertEquals("closed", (session().state as TabState<*>).selected, "the state keeps the selection; the shown tab falls back")
        assertEquals(emptyList<String>(), bought)
    }

    @Test
    fun `a click in the tick a tab switch changed its slot runs nothing, and the next tick runs the new tab`() {
        val shop = shop()
        menus.open(steve.player, shop.menu, shop.start())
        steve.click(1)
        assertTrue(steve.click(10).isCancelled)
        assertEquals(emptyList<String>(), bought, "the client sent this click while it still showed the sword")
        server.tick()
        steve.click(10)
        assertEquals(listOf("chestplate at 0"), bought)
    }

    @Test
    fun `routes into a tab menu stay locked and an un-cancel is re-cancelled`() {
        server.listen(
            object : Listener {
                @EventHandler(priority = EventPriority.HIGH)
                fun onClick(event: InventoryClickEvent) {
                    event.isCancelled = false
                }
            },
        )
        val shop = shop()
        menus.open(steve.player, shop.menu, shop.start())
        val size = 27
        val refused = listOf(
            steve.click(size + 3, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY),
            steve.click(size + 3, ClickType.NUMBER_KEY, InventoryAction.HOTBAR_SWAP),
            steve.click(10, ClickType.NUMBER_KEY, InventoryAction.HOTBAR_SWAP),
            steve.click(10, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY),
            steve.click(10, ClickType.DOUBLE_CLICK, InventoryAction.COLLECT_TO_CURSOR),
            steve.click(1, by = server.player("Staff")),
        )
        assertTrue(refused.all { it.isCancelled })
        assertEquals("weapons", (session().state as TabState<*>).selected, "another viewer's click must not switch tabs")
        // A number key or shift-click on a menu slot presses its button and moves nothing; double-click presses nothing.
        assertEquals(listOf("sword at 0", "sword at 1"), bought)
    }

    @Test
    fun `a tab menu's icons get the menu's placeholders`() {
        val marker = Placeholder.unparsed("marker", "tab")
        val shop = tabMenu<Count>(MenuLayout.chest(1)) {
            buttons(listOf(0))
            placeholders { marker }
            tab("only", Count()) { icon = pane }
        }
        menus.open(steve.player, shop.menu, shop.start())
        assertTrue(resolvers.isNotEmpty() && resolvers.all { it.has("marker") })
    }

    @Test
    fun `a title that names the tab reopens the view at a switch, and the new view still switches back`() {
        val shop = shop(titleNamesTab = true)
        menus.open(steve.player, shop.menu, shop.start())
        steve.click(1)
        server.tick()
        assertEquals(2, server.inventories.size)
        assertNotEquals(server.inventories[0].inventory, steve.view.topInventory)
        steve.click(0)
        assertEquals("weapons", (session().state as TabState<*>).selected)
    }

    @Test
    fun `tab content cannot draw over a tab button, and its fill leaves the buttons to the bar`() {
        val bad = tabMenu<Count>(MenuLayout.chest(1)) {
            buttons(listOf(0))
            tab("only", Count()) {
                icon = pane
                render { slot(0, pane) }
            }
        }
        assertThrows<IllegalArgumentException> { bad.menu.draw(bad.start()) }
        val filled = tabMenu<Count>(MenuLayout.chest(1)) {
            buttons(listOf(0, 1))
            tab("only", Count()) {
                icon = pane
                render { fill(item(Material.STONE)) }
            }
        }.let { it.menu.draw(it.start()).icons }
        assertEquals(pane, filled[0])
        assertEquals(null, filled[1], "an unused button slot without a fill stays empty")
        assertEquals(item(Material.STONE), filled[2])
    }

    @Test
    fun `a tab menu needs tabs with icons, distinct ids and a button for each`() {
        assertThrows<IllegalArgumentException> { tabMenu<Count>(MenuLayout.chest(1)) { buttons(listOf(0)) } }
        assertThrows<IllegalArgumentException> { tabMenu<Count>(MenuLayout.chest(1)) { tab("a", Count()) {} } }
        assertThrows<IllegalArgumentException> {
            tabMenu<Count>(MenuLayout.chest(1)) {
                buttons(listOf(0))
                tab("a", Count()) { icon = pane }
                tab("b", Count()) { icon = pane }
            }
        }
        assertThrows<IllegalArgumentException> {
            tabMenu<Count>(MenuLayout.chest(1)) {
                buttons(listOf(0, 1))
                tab("a", Count()) { icon = pane }
                tab("a", Count()) { icon = pane }
            }
        }
        val shop = shop()
        assertThrows<IllegalArgumentException> { shop.start("nope") }
        assertEquals(listOf("weapons", "armour", "staff"), shop.ids)
    }
}
