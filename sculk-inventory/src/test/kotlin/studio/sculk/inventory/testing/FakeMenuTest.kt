@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory.testing

import org.bukkit.Material
import org.bukkit.entity.Player
import org.bukkit.event.inventory.ClickType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.inventory.MenuInput
import studio.sculk.inventory.MenuLayout
import studio.sculk.inventory.menu
import studio.sculk.inventory.stack
import studio.sculk.item.item
import java.lang.reflect.Proxy

class FakeMenuTest {
    private val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
        if (method.name == "getName") "Steve" else null
    } as Player

    private val confirm = menu(MenuLayout.HOPPER) { render { slot(2, item(Material.LIME_CONCRETE)) { close() } } }

    private val counter = menu<Int>(MenuLayout.chest(1)) {
        title("<primary>Count <count>") { mapOf("count" to it) }
        pattern("# # # - . + # # >")
        ingredient('#', item(Material.GRAY_STAINED_GLASS_PANE))
        render { count ->
            slot(slots.marked('-'), item(Material.RED_CONCRETE)) { update { it - 1 } }
            slot(slots.marked('+'), item(Material.LIME_CONCRETE)) { update { it + 1 } }
            if (count > 0) slot(slots.marked('>'), item(Material.ARROW)) { show(confirm) }
        }
    }

    @Test
    fun `a click runs the slot's handler and the menu redraws from the new state`() {
        val fake = FakeMenu(counter, 0, player)
        assertEquals(listOf(3, 5), fake.buttons)
        assertTrue(fake.click(5))
        assertEquals(1, fake.state)
        assertEquals(mapOf("count" to 1), fake.titleValues)
        assertEquals(Material.ARROW, fake.items[8]?.type)
        assertFalse(fake.click(0), "a pane does nothing")
    }

    @Test
    fun `a handler that opens another menu closes this one and hands over the next`() {
        val fake = FakeMenu(counter, 1, player)
        fake.click(8)
        assertFalse(fake.isOpen)
        val next = fake.next(confirm)
        next.click(2)
        assertFalse(next.isOpen)
        assertThrows<IllegalStateException> { fake.click(5) }
        assertThrows<IllegalStateException> { fake.next(counter) }
    }

    @Test
    fun `a snapshot draws the title, one letter per item and the slots that act`() {
        val expected = """
            title: <primary>Count <count> {count=1}
            a a a b . c a a d
            a: ItemSpec(GRAY_STAINED_GLASS_PANE)
            b: ItemSpec(RED_CONCRETE)
            c: ItemSpec(LIME_CONCRETE)
            d: ItemSpec(ARROW)
            buttons: 3, 5, 8
        """.trimIndent()
        assertEquals(expected, FakeMenu(counter, 1, player).snapshot())
    }

    @Test
    fun `put places into an input as the player would, and closing hands back what is left`() {
        lateinit var gems: MenuInput
        val sell = menu<Int>(MenuLayout.HOPPER) {
            title("Sell")
            gems = input(listOf(0, 1), accepts = { it.type == Material.EMERALD }, max = 8) { update { items(gems).sumOf { it.amount } } }
            render { slot(4, item(Material.GOLD_INGOT)) { take(gems) } }
        }
        val fake = FakeMenu(sell, 0, player)
        assertEquals(stack(Material.EMERALD, 2), fake.put(0, stack(Material.EMERALD, 10)))
        assertEquals(stack(Material.DIRT, 1), fake.put(1, stack(Material.DIRT, 1)))
        assertEquals(stack(Material.EMERALD, 2), fake.put(1, stack(Material.EMERALD, 3), ClickType.RIGHT))
        assertEquals(9, fake.state)
        val expected = """
            title: Sell
            _ _ . . a
            a: ItemSpec(GOLD_INGOT)
            buttons: 4
            inputs: 0=EMERALD x8, 1=EMERALD x1
        """.trimIndent()
        assertEquals(expected, fake.snapshot())
        fake.close()
        assertEquals(listOf(stack(Material.EMERALD, 8), stack(Material.EMERALD, 1)), fake.returned)
    }

    @Test
    fun `launching from a handler is refused, as the fake runs no coroutines`() {
        val launching = menu(MenuLayout.HOPPER) { render { slot(0, item(Material.CLOCK)) { launch { } } } }
        assertThrows<UnsupportedOperationException> { FakeMenu(launching, Unit, player).click(0) }
    }
}
