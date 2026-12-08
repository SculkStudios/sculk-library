@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import org.bukkit.Material
import org.bukkit.event.inventory.ClickType
import org.bukkit.event.inventory.InventoryAction
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.item
import kotlin.random.Random

/**
 * Random click sequences against a ticking, redrawing, retitling menu with input slots, through the real listeners:
 * whatever the client sends, and whenever the menu closes, reopens or the player leaves, no item is made or lost.
 */
class MenuInputFuzzTest {
    private data class Busy(val changes: Int = 0, val phase: Int = 0)

    private lateinit var deposit: MenuInput
    private val banked = mutableListOf<ItemStack>()

    // One row: 0 to 2 take emeralds and stone up to 16, 4 animates every tick, 6 shows the changes, 8 banks the inputs.
    private val busy = menu<Busy>(MenuLayout.chest(1)) {
        title("Busy <phase>") { mapOf("phase" to it.phase) }
        tickEvery(1)
        deposit = input(listOf(0, 1, 2), accepts = { it.type != Material.DIRT }, max = 16) { update { it.copy(changes = it.changes + 1) } }
        render { state ->
            animate(4, listOf(item(Material.RED_WOOL), item(Material.BLUE_WOOL)))
            slot(6, item(Material.PAPER) { name = "Changes ${state.changes}" })
            slot(8, item(Material.GOLD_INGOT)) { banked += take(deposit) }
            fill(item(Material.GRAY_STAINED_GLASS_PANE))
        }
    }

    private val kinds = listOf(Material.EMERALD, Material.STONE, Material.DIRT)
    private val clicks = listOf(
        ClickType.LEFT,
        ClickType.RIGHT,
        ClickType.SHIFT_LEFT,
        ClickType.NUMBER_KEY,
        ClickType.SWAP_OFFHAND,
        ClickType.DOUBLE_CLICK,
        ClickType.DROP,
        ClickType.CONTROL_DROP,
        ClickType.MIDDLE,
        ClickType.CREATIVE,
    )

    @Test
    fun `no click, drag, tick, redraw, reopen, close or quit in any order makes or loses an item`() {
        repeat(RUNS) { run -> fuzz(Random(run), run) }
    }

    private fun fuzz(random: Random, run: Int) {
        val server = FakeServer.start()
        val scope = server.scope("menu-input-fuzz")
        val menus = Menus(server.plugin, server.tasks, scope).apply { icon = { _, _, _ -> null } }
        val steve = server.player("Steve")
        banked.clear()
        try {
            repeat(12) {
                val tag = if (random.nextInt(4) == 0) "x" else ""
                steve.own.slots[random.nextInt(41)] = stack(kinds.random(random), random.nextInt(1, 65), tag = tag)
            }
            steve.cursor = if (random.nextBoolean()) stack(kinds.random(random), random.nextInt(1, 65)) else null
            var session = menus.open(steve.player, busy, Busy())
            server.tickOnce()
            val before = totals(steve, session, server)
            repeat(STEPS) { step ->
                val where = "run $run step $step"
                when (random.nextInt(10)) {
                    in 0..4 -> click(steve, session.isOpen, random, where)

                    5 -> drag(steve, session, random, where)

                    6 -> server.tickOnce()

                    7 -> session.update { it.copy(phase = random.nextInt(2)) }

                    8 -> if (random.nextInt(4) == 0) steve.player.closeInventory() else session.refresh()

                    else -> if (!session.isOpen) {
                        session = menus.open(steve.player, busy, Busy())
                        server.tickOnce()
                    }
                }
                assertEquals(before, totals(steve, session, server), where)
                if (session.isOpen) checkWindow(steve, session, where)
            }
            steve.quit()
            server.tick()
            assertTrue(session.items(deposit).isEmpty(), "run $run: the inputs kept items after the player left")
            assertEquals(before, totals(steve, session, server), "run $run after leaving")
        } finally {
            if (!scope.isClosed) scope.close()
            server.tick()
            server.close()
        }
    }

    // Any click a client can send: on input slots, locked slots and the player's own slots, with any type.
    private fun click(steve: FakeServer.FakePlayer, open: Boolean, random: Random, where: String) {
        val raw = random.nextInt(-1, SIZE + 36)
        val type = clicks.random(random)
        val action = when (type) {
            ClickType.SHIFT_LEFT -> InventoryAction.MOVE_TO_OTHER_INVENTORY
            ClickType.NUMBER_KEY -> InventoryAction.HOTBAR_SWAP
            ClickType.DOUBLE_CLICK -> InventoryAction.COLLECT_TO_CURSOR
            ClickType.DROP, ClickType.CONTROL_DROP -> InventoryAction.DROP_ONE_SLOT
            else -> InventoryAction.PICKUP_ALL
        }
        val event = if (type == ClickType.NUMBER_KEY) {
            steve.click(raw, type, action, hotbar = random.nextInt(9))
        } else {
            steve.click(raw, type, action)
        }
        if (open && raw in 0 until SIZE) assertTrue(event.isCancelled, "$where: a $type on menu slot $raw went ahead")
    }

    // A drag of the cursor over random slots, built as vanilla would build it; when it goes ahead, vanilla's writes follow.
    private fun drag(steve: FakeServer.FakePlayer, session: MenuSession<Busy>, random: Random, where: String) {
        if (!session.isOpen) return
        val cursor = steve.cursor ?: return
        val raws = List(random.nextInt(1, 4)) { random.nextInt(0, SIZE + 36) }.distinct()
        val single = random.nextBoolean()
        val shown = steve.view.topInventory
        val current = raws.associateWith { raw -> if (raw < SIZE) shown.getItem(raw) else steve.own.slots[playerIndex(raw)] }
        val targets = raws.filter { current[it] == null || current[it]?.isSimilar(cursor) == true }.take(cursor.amount)
        if (targets.isEmpty()) return
        val each = if (single) 1 else cursor.amount / targets.size
        var left = cursor.amount
        val after = targets.associateWith { raw ->
            val here = current[raw]?.amount ?: 0
            val put = minOf(each, cursor.maxStackSize - here)
            left -= put
            cursor.copy(here + put)
        }
        val event = steve.drag(after, cursor.clone(), if (left == 0) null else cursor.copy(left), right = single)
        if (event.isCancelled) return
        assertTrue(after.keys.filter { it < SIZE }.all { it in deposit.slots }, "$where: a drag reached a locked slot")
        after.forEach { (raw, item) -> if (raw < SIZE) shown.setItem(raw, item) else steve.own.slots[playerIndex(raw)] = item }
        steve.cursor = if (left == 0) null else cursor.copy(left)
    }

    // The window shows exactly what the inputs hold, and no locked slot shows a player's item.
    private fun checkWindow(steve: FakeServer.FakePlayer, session: MenuSession<Busy>, where: String) {
        val window = steve.menu?.inventory ?: return
        val shown = deposit.slots.mapNotNull { window.getItem(it) }
        assertEquals(session.items(deposit), shown, "$where: the window shows other items than the inputs hold")
        for (slot in 0 until SIZE) {
            if (slot in deposit.slots) continue
            val item = window.getItem(slot)
            assertTrue(item == null || item.type !in kinds, "$where: locked slot $slot shows $item")
        }
    }

    // Raw slots below a one-row menu: 9 to 35 are storage 9 to 35, 36 to 44 the hotbar.
    private fun playerIndex(raw: Int): Int = if (raw - SIZE < 27) raw else raw - SIZE - 27

    private fun totals(steve: FakeServer.FakePlayer, session: MenuSession<Busy>, server: FakeServer): Map<String, Int> =
        (steve.own.slots.values.filterNotNull() + listOfNotNull(steve.cursor) + session.items(deposit) + banked + server.dropped)
            .groupBy { it.toString().substringBefore(" x") }
            .mapValues { (_, stacks) -> stacks.sumOf { it.amount } }

    private companion object {
        const val SIZE = 9
        const val RUNS = 200
        const val STEPS = 150
    }
}
