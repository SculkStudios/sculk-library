@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import org.bukkit.Material
import org.bukkit.event.inventory.ClickType
import org.bukkit.inventory.ItemStack
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import kotlin.random.Random

/** The moves Sculk makes for input slots, without a server: what each click does, and that none makes or loses an item. */
class InputMovesTest {
    private val emeralds = MenuInput(listOf(0, 1), max = 16) { it.type == Material.EMERALD }
    private val anything = MenuInput(listOf(2), max = 64) { true }
    private val inputs = mapOf(0 to emeralds, 1 to emeralds, 2 to anything)
    private val held = HashMap<Int, ItemStack>()
    private val player = TestPlayerStacks()

    private fun moves(cursor: ItemStack? = null) = InputMoves(inputs, held, player, cursor)

    @Test
    fun `a left click places what the input takes, up to its cap, and leaves the rest on the cursor`() {
        val moves = moves(stack(Material.EMERALD, 40))
        moves.click(0, ClickType.LEFT, -1)
        assertEquals(stack(Material.EMERALD, 16), held[0])
        assertEquals(stack(Material.EMERALD, 24), moves.cursor)
        assertEquals(setOf(0), moves.changed)
    }

    @Test
    fun `an item the input does not accept stays on the cursor`() {
        val moves = moves(stack(Material.DIRT, 5))
        moves.click(0, ClickType.LEFT, -1)
        moves.click(0, ClickType.RIGHT, -1)
        assertTrue(held.isEmpty())
        assertEquals(stack(Material.DIRT, 5), moves.cursor)
        assertTrue(moves.changed.isEmpty())
    }

    @Test
    fun `a right click places one and picks up half, rounding up`() {
        val moves = moves(stack(Material.EMERALD, 3))
        moves.click(0, ClickType.RIGHT, -1)
        assertEquals(stack(Material.EMERALD, 1), held[0])
        assertEquals(stack(Material.EMERALD, 2), moves.cursor)
        held[2] = stack(Material.STONE, 5)
        val pick = moves()
        pick.click(2, ClickType.RIGHT, -1)
        assertEquals(stack(Material.STONE, 3), pick.cursor)
        assertEquals(stack(Material.STONE, 2), held[2])
    }

    @Test
    fun `unlike stacks swap only when the cursor's whole stack fits the slot`() {
        held[0] = stack(Material.EMERALD, 4)
        val tooMany = moves(stack(Material.EMERALD, 30, tag = "other"))
        tooMany.click(0, ClickType.LEFT, -1)
        assertEquals(stack(Material.EMERALD, 4), held[0])
        val fits = moves(stack(Material.EMERALD, 10, tag = "other"))
        fits.click(0, ClickType.LEFT, -1)
        assertEquals(stack(Material.EMERALD, 10, tag = "other"), held[0])
        assertEquals(stack(Material.EMERALD, 4), fits.cursor)
    }

    @Test
    fun `shift-click from the player tops up stacks first, then fills empty accepting slots, and keeps the rest`() {
        held[1] = stack(Material.EMERALD, 10)
        held[2] = stack(Material.STONE, 1)
        player[5] = stack(Material.EMERALD, 30)
        val moves = moves()
        moves.fromPlayer(5)
        assertEquals(stack(Material.EMERALD, 16), held[1])
        assertEquals(stack(Material.EMERALD, 16), held[0])
        assertEquals(stack(Material.EMERALD, 8), player[5])
        assertEquals(setOf(5), moves.touched)
    }

    @Test
    fun `shift-click out of an input fills the hotbar from its right end`() {
        held[2] = stack(Material.STONE, 70, max = 64)
        player[8] = stack(Material.STONE, 60)
        val moves = moves()
        moves.click(2, ClickType.SHIFT_LEFT, -1)
        assertEquals(stack(Material.STONE, 64), player[8])
        assertEquals(stack(Material.STONE, 64), player[7])
        assertEquals(stack(Material.STONE, 2), player[6])
        assertNull(held[2])
    }

    @Test
    fun `a number key swaps with the hotbar only when the hotbar's stack is accepted and fits`() {
        held[0] = stack(Material.EMERALD, 2)
        player[3] = stack(Material.DIRT, 1)
        moves().click(0, ClickType.NUMBER_KEY, 3)
        assertEquals(stack(Material.EMERALD, 2), held[0])
        player[3] = stack(Material.EMERALD, 20)
        moves().click(0, ClickType.NUMBER_KEY, 3)
        assertEquals(stack(Material.EMERALD, 2), held[0], "20 is over the cap of 16")
        player.slots.remove(3)
        moves().click(0, ClickType.NUMBER_KEY, 3)
        assertNull(held[0])
        assertEquals(stack(Material.EMERALD, 2), player[3])
    }

    @Test
    fun `the offhand key swaps with the offhand slot`() {
        player[InputMoves.OFFHAND] = stack(Material.EMERALD, 5)
        moves().click(1, ClickType.SWAP_OFFHAND, -1)
        assertEquals(stack(Material.EMERALD, 5), held[1])
        assertNull(player[InputMoves.OFFHAND])
    }

    @Test
    fun `drops, middle clicks and double clicks move nothing`() {
        held[2] = stack(Material.STONE, 5)
        for (type in listOf(ClickType.DROP, ClickType.CONTROL_DROP, ClickType.MIDDLE, ClickType.DOUBLE_CLICK, ClickType.CREATIVE)) {
            val moves = moves(stack(Material.STONE, 3))
            moves.click(2, type, -1)
            assertTrue(moves.changed.isEmpty(), "$type")
        }
        assertEquals(stack(Material.STONE, 5), held[2])
    }

    @Test
    fun `a drag is allowed only into input slots that take the item within the cap`() {
        assertTrue(moves().allows(mapOf(0 to stack(Material.EMERALD, 8), 2 to stack(Material.EMERALD, 8))))
        assertFalse(moves().allows(mapOf(0 to stack(Material.EMERALD, 17))), "over the cap")
        assertFalse(moves().allows(mapOf(0 to stack(Material.DIRT, 1))), "not accepted")
        assertFalse(moves().allows(mapOf(3 to stack(Material.EMERALD, 1))), "not an input slot")
        held[2] = stack(Material.STONE, 1)
        assertFalse(moves().allows(mapOf(2 to stack(Material.EMERALD, 2))), "the slot holds something else")
    }

    @Test
    fun `a predicate that refuses is asked with the item the move would put in`() {
        val asked = mutableListOf<ItemStack>()
        val moves = InputMoves(inputs, held, player, stack(Material.EMERALD, 3)) { _, item ->
            asked += item
            false
        }
        moves.click(0, ClickType.LEFT, -1)
        assertEquals(listOf(stack(Material.EMERALD, 3)), asked)
        assertTrue(held.isEmpty())
    }

    @Test
    fun `no sequence of clicks makes or loses an item, and inputs only ever hold what they accept within their cap`() {
        val kinds = listOf(Material.EMERALD, Material.STONE, Material.DIRT)
        val clicks =
            listOf(ClickType.LEFT, ClickType.RIGHT, ClickType.SHIFT_LEFT, ClickType.NUMBER_KEY, ClickType.SWAP_OFFHAND, ClickType.DROP)
        repeat(500) { run ->
            val random = Random(run)
            held.clear()
            player.slots.clear()
            repeat(10) {
                player[random.nextInt(41)] =
                    stack(kinds.random(random), random.nextInt(1, 65), tag = if (random.nextInt(4) == 0) "x" else "")
            }
            var cursor: ItemStack? = if (random.nextBoolean()) stack(kinds.random(random), random.nextInt(1, 65)) else null
            val before = totals(cursor)
            repeat(200) {
                val moves = InputMoves(inputs, held, player, cursor)
                when (random.nextInt(3)) {
                    0 -> moves.fromPlayer(random.nextInt(41))
                    else -> moves.click(random.nextInt(3), clicks.random(random), random.nextInt(-1, 9))
                }
                cursor = moves.cursor
                assertEquals(before, totals(cursor), "run $run")
                held.forEach { (slot, item) ->
                    val input = inputs.getValue(slot)
                    assertTrue(input.accepts(item) && item.amount in 1..InputMoves.cap(input, item), "run $run: slot $slot holds $item")
                }
                player.slots.values.forEach { assertTrue(it.amount in 1..it.maxStackSize, "run $run: the player holds $it") }
            }
        }
    }

    private fun totals(cursor: ItemStack?): Map<String, Int> =
        (held.values + player.slots.values + listOfNotNull(cursor)).groupBy { it.toString().substringBefore(" x") }
            .mapValues { (_, stacks) -> stacks.sumOf { it.amount } }
}
