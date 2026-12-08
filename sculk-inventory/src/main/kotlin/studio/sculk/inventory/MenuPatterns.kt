package studio.sculk.inventory

import studio.sculk.annotation.SculkExperimental
import studio.sculk.item.ItemSpec

/**
 * A menu's slots by region and by the symbols of its pattern, in reading order: left to right, then top to
 * bottom. Read it as [MenuRender.slots]: `paginate(slots.marked('x'), entries, page) { ... }`.
 */
@SculkExperimental
public class Slots internal constructor(private val layout: MenuLayout, private val pattern: MenuPattern?) {
    private val columns: Int get() = layout.columns
    private val rows: Int get() = layout.size / layout.columns

    /** Every slot. */
    public val all: List<Int> get() = (0 until layout.size).toList()

    /** The slots of [row], counted from zero. */
    public fun row(row: Int): List<Int> {
        require(row in 0 until rows) { "row $row is outside $layout" }
        return List(columns) { row * columns + it }
    }

    /** The slots of [column], counted from zero. */
    public fun column(column: Int): List<Int> {
        require(column in 0 until columns) { "column $column is outside $layout" }
        return List(rows) { it * columns + column }
    }

    /** The slots on the menu's edge: its first and last row and column. */
    public val border: List<Int> get() = all.filter { onEdge(it) }

    /** The slots inside the border; none for a menu of fewer than three rows or columns. */
    public val inner: List<Int> get() = all.filterNot { onEdge(it) }

    /** The slots [symbol] marks in the menu's pattern. Throws when the menu has no pattern or the pattern no [symbol]. */
    public fun marked(symbol: Char): List<Int> {
        val shape = requireNotNull(pattern) { "this menu has no pattern; declare one with pattern(...)" }
        return requireNotNull(shape.slots[symbol]) { "the pattern has no '$symbol'" }
    }

    private fun onEdge(slot: Int): Boolean {
        val row = slot / columns
        val column = slot % columns
        return row == 0 || row == rows - 1 || column == 0 || column == columns - 1
    }
}

/** A menu's pattern: one string per row, one symbol per slot, spaces between symbols ignored. */
internal class MenuPattern private constructor(val slots: Map<Char, List<Int>>) {
    companion object {
        fun parse(layout: MenuLayout, rows: List<String>): MenuPattern {
            val height = layout.size / layout.columns
            require(rows.size == height) { "$layout has $height rows; the pattern has ${rows.size}" }
            val slots = linkedMapOf<Char, MutableList<Int>>()
            rows.forEachIndexed { row, text ->
                val symbols = text.filterNot { it == ' ' }
                require(symbols.length == layout.columns) {
                    "pattern row $row has ${symbols.length} symbols; $layout has ${layout.columns}"
                }
                symbols.forEachIndexed { column, symbol -> slots.getOrPut(symbol) { mutableListOf() } += row * layout.columns + column }
            }
            return MenuPattern(slots)
        }
    }
}

/** What a pattern symbol shows in every render, and what a click on it does. */
internal class Ingredient<S : Any>(val item: ItemSpec, val onClick: (MenuClick<S>.() -> Unit)?)
