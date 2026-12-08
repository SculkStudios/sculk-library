@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import org.bukkit.Material
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryAction
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.ResourceScope
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec
import studio.sculk.item.item
import java.util.concurrent.CopyOnWriteArrayList

/** Scrolled menus: the geometry, the diff on a scroll, and clicks on a list that changes under them. */
class ScrollMenuTest {
    private val server = FakeServer.start()
    private val scope = ResourceScope.root("scroll-test")
    private val menus = Menus(server.plugin, server.tasks, scope).apply { icon = { _, _, _ -> null } }
    private val steve = server.player("Steve")
    private val up = item(Material.ARROW) { amount = 1 }
    private val down = item(Material.ARROW) { amount = 2 }

    /** An offer: [id] is its key, [price] shows on its icon, [stock] does not. */
    private data class Offer(val id: Int, val price: Int = 1, val stock: Int = 1)

    private fun icon(offer: Offer): ItemSpec = item(Material.STONE) {
        amount = offer.id % 64 + 1
        name = "Offer ${offer.id} for ${offer.price}"
    }

    private val offers = CopyOnWriteArrayList((0 until 20).map { Offer(it) })
    private val sold = mutableListOf<Offer>()

    // Two rows of three in the middle of a chest of four rows; up at slot 8, down at slot 35.
    private val market = menu<Int>(MenuLayout.chest(4)) {
        render { offset ->
            val scroll = scroll(
                rows = 1..2,
                columns = 3..5,
                entries = { offers.toList() },
                offset = offset,
                icon = ::icon,
                key = { it.id },
            ) { offer -> sold += offer }
            scrollButtons(scroll, backSlot = 8, forwardSlot = 35, backIcon = up, forwardIcon = down) { next -> update { next } }
        }
    }

    @AfterEach
    fun stop() {
        if (!scope.isClosed) scope.close()
        server.tick()
        server.close()
    }

    private fun session() = checkNotNull(steve.menu).session

    private fun shownIds(): List<Int?> = listOf(12, 13, 14, 21, 22, 23).map { slot ->
        session().shown[slot]?.let { spec -> (spec.amount - 1) }
    }

    @Test
    fun `vertical scrolling moves a row per line and clamps to the last full view`() {
        val area = ScrollArea(0..1, 0..2, ScrollDirection.VERTICAL)
        assertEquals(listOf(0 to 0 to 3, 0 to 1 to 4, 0 to 2 to 5, 1 to 0 to 6, 1 to 1 to 7), area.cells(1, 8))
        val scroll = area.scroll(size = 8, offset = 9)
        assertEquals(1, scroll.offset)
        assertEquals(1, scroll.max)
        assertTrue(scroll.canScrollBack && !scroll.canScrollForward)
        assertEquals(0, area.scroll(size = 0, offset = 3).max)
    }

    @Test
    fun `horizontal scrolling moves a column per line, entries filling columns top to bottom`() {
        val area = ScrollArea(1..2, 0..2, ScrollDirection.HORIZONTAL)
        assertEquals(listOf(1 to 0 to 2, 2 to 0 to 3, 1 to 1 to 4, 2 to 1 to 5, 1 to 2 to 6), area.cells(1, 7))
        assertEquals(1, area.scroll(size = 7, offset = 5).offset)
    }

    @Test
    fun `scrolling a row writes only the slots whose item changed and the buttons that appear`() {
        menus.open(steve.player, market, 0)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), shownIds())
        assertEquals(down, session().shown[35])
        assertEquals(null, session().shown[8], "no way back from the top")
        val inventory = server.inventories.single()
        val before = inventory.writes
        steve.click(35)
        assertEquals(listOf(3, 4, 5, 6, 7, 8), shownIds())
        assertEquals(7, inventory.writes - before, "six content slots and the back button")
        assertEquals(1, session().state)
    }

    @Test
    fun `scroll buttons stop at either end and a step never passes the list`() {
        val render = MenuRender<Int>(MenuLayout.chest(1))
        render.scrollButtons(Scroll(offset = 2, max = 3), backSlot = 0, forwardSlot = 8, backIcon = up, forwardIcon = down, step = 5) {}
        assertEquals(setOf(0, 8), render.icons.keys)
        assertThrows<IllegalArgumentException> { render.scrollButtons(Scroll(0, 0), 0, 8, up, down, step = 0) {} }
        val turns = mutableListOf<Int>()
        menu<Int>(MenuLayout.chest(1)) {
            render { scrollButtons(Scroll(offset = 2, max = 3), 0, 8, up, down, step = 5) { turns += it } }
        }.let { menus.open(steve.player, it, 0) }
        steve.click(0)
        steve.click(8)
        assertEquals(listOf(0, 3), turns)
    }

    @Test
    fun `a click on an entry that moved since the draw runs nothing and shows the list as it is now`() {
        menus.open(steve.player, market, 0)
        offers.add(0, Offer(99))
        assertTrue(steve.click(12).isCancelled)
        assertEquals(emptyList<Offer>(), sold, "slot 12 showed offer 0, which is no longer there")
        assertEquals(99 % 64, shownIds().first())
        server.tick()
        steve.click(12)
        assertEquals(listOf(Offer(99)), sold)
    }

    @Test
    fun `a click on an entry removed since the draw runs nothing`() {
        offers.subList(6, offers.size).clear()
        menus.open(steve.player, market, 0)
        offers.removeAt(5)
        steve.click(23)
        assertEquals(emptyList<Offer>(), sold)
        assertEquals(null, session().shown[23])
    }

    @Test
    fun `a click is refused when the entry's icon changed, and gets the current entry when only unseen data did`() {
        menus.open(steve.player, market, 0)
        offers[0] = Offer(0, price = 5)
        steve.click(12)
        assertEquals(emptyList<Offer>(), sold, "the player was shown the old price")
        server.tick()
        offers[0] = Offer(0, price = 5, stock = 0)
        steve.click(12)
        assertEquals(listOf(Offer(0, price = 5, stock = 0)), sold, "the handler checks the stock it is handed now")
    }

    @Test
    fun `a content click in the tick a scroll moved it runs nothing`() {
        menus.open(steve.player, market, 0)
        steve.click(35)
        steve.click(12)
        assertEquals(emptyList<Offer>(), sold, "the client clicked offer 0, the slot shows offer 3 now")
        server.tick()
        steve.click(12)
        assertEquals(listOf(Offer(3)), sold)
    }

    @Test
    fun `burst clicks on a scrolling list never hand out an entry twice or one not shown`() {
        offers.subList(9, offers.size).clear()
        val claim = menu<Int>(MenuLayout.chest(4)) {
            render { offset ->
                val scroll = scroll(1..2, 3..5, { offers.toList() }, offset, ::icon, key = { it.id }) { offer ->
                    sold += offer
                    offers.remove(offer)
                    refresh()
                }
                scrollButtons(scroll, 8, 35, up, down) { next -> update { next } }
            }
        }
        menus.open(steve.player, claim, 0)
        repeat(30) {
            steve.click(12)
            steve.click(35)
            steve.click(13)
            if (it % 3 == 0) server.tick()
        }
        assertEquals(sold.distinct(), sold)
        assertTrue(sold.size <= 9)
    }

    @Test
    fun `redraw shows a changed source without rebuilding unchanged slots`() {
        val session = menus.open(steve.player, market, 0)
        val inventory = server.inventories.single()
        val before = inventory.writes
        offers[1] = Offer(40)
        session.redraw()
        assertEquals(1, inventory.writes - before)
        assertEquals(40, shownIds()[1])
    }

    @Test
    fun `number keys, shift-clicks and drops on a scrolled slot move nothing`() {
        menus.open(steve.player, market, 0)
        listOf(
            steve.click(12, ClickType.NUMBER_KEY, InventoryAction.HOTBAR_SWAP),
            steve.click(13, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY),
            steve.click(14, ClickType.DROP, InventoryAction.DROP_ONE_SLOT),
            steve.click(40, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY),
            steve.click(40, ClickType.NUMBER_KEY, InventoryAction.HOTBAR_SWAP),
        ).forEach { assertTrue(it.isCancelled) }
    }

    @Test
    fun `a scroll area must lie inside the menu`() {
        val render = MenuRender<Int>(MenuLayout.chest(2))
        assertThrows<IllegalArgumentException> { render.scroll(0..2, 0..8, { listOf(1) }, 0, { up }) }
        assertThrows<IllegalArgumentException> { render.scroll(0..0, 5..9, { listOf(1) }, 0, { up }) }
        assertThrows<IllegalArgumentException> { render.scroll(1..0, 0..1, { listOf(1) }, 0, { up }) }
    }
}
