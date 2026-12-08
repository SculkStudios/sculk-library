@file:OptIn(SculkExperimental::class)

package studio.sculk.inventory

import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.item

class MenuPatternTest {
    private val pane = item(Material.GRAY_STAINED_GLASS_PANE)
    private val gem = item(Material.EMERALD)

    @Test
    fun `a pattern's ingredients fill the slots their symbol marks, and the render may draw over them`() {
        val shop = menu<Int>(MenuLayout.chest(3)) {
            pattern(
                "# # # # # # # # #",
                "# x x x x x x x #",
                "# # # # c # # # #",
            )
            ingredient('#', pane)
            render { count ->
                slot(slots.marked('x').take(count), gem)
                slot(slots.marked('c').single(), item(Material.BARRIER))
            }
        }
        val drawn = shop.draw(2).icons
        assertEquals(19 + 2 + 1, drawn.size, "every '#', two of the 'x' and the 'c'")
        assertEquals(listOf(10, 11), drawn.filterValues { it == gem }.keys.toList())
        assertEquals(pane, drawn[0])
        assertEquals(Material.BARRIER, drawn[22]?.type)
        assertEquals((12..16).toList(), (12..16).filter { it !in drawn })
    }

    @Test
    fun `slots name rows, columns, the border and what lies inside it`() {
        val slots = menu<Int>(MenuLayout.chest(3)) {}.draw(0).slots
        assertEquals((18..26).toList(), slots.row(2))
        assertEquals(listOf(0, 9, 18), slots.column(0))
        assertEquals((10..16).toList(), slots.inner)
        assertEquals(20, slots.border.size)
        assertEquals(27, slots.all.size)
    }

    @Test
    fun `a pattern that does not fit the layout, or an ingredient it lacks, is refused at declaration`() {
        assertThrows<IllegalArgumentException> { menu<Int>(MenuLayout.chest(2)) { pattern("#########") } }
        assertThrows<IllegalArgumentException> { menu<Int>(MenuLayout.chest(1)) { pattern("########") } }
        assertThrows<IllegalArgumentException> {
            menu<Int>(MenuLayout.chest(1)) {
                pattern("#########")
                ingredient('x', gem)
            }
        }
        assertThrows<IllegalArgumentException> { menu<Int>(MenuLayout.chest(1)) { ingredient('#', gem) } }
        assertThrows<IllegalArgumentException> { menu<Int>(MenuLayout.chest(1)) {}.draw(0).slots.marked('#') }
    }

    @Test
    fun `a stateless menu draws from no state`() {
        val hub = menu(MenuLayout.HOPPER) {
            pattern("a b c d e")
            render { slot(slots.marked('c'), gem) }
        }
        assertEquals(mapOf(2 to gem), hub.draw(Unit).icons)
    }
}
