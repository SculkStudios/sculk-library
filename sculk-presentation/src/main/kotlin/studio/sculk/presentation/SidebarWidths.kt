@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.format.TextDecoration
import studio.sculk.annotation.SculkExperimental

/**
 * Line widths in the client's default font, in pixels, for lining sidebar lines up. Each glyph's advance
 * includes its one-pixel gap, and bold adds a pixel; glyphs outside the table count as the common six.
 */
internal object SidebarWidths {
    private const val COMMON = 6
    private const val SPACE = 4
    private const val BOLD_SPACE = 5

    private val NARROW: Map<Char, Int> = buildMap {
        "!',.:;|i".forEach { put(it, 2) }
        "`l".forEach { put(it, 3) }
        " I[]t".forEach { put(it, 4) }
        "\"()*<>fk{}".forEach { put(it, 5) }
        "@~".forEach { put(it, 7) }
    }

    fun width(component: Component): Int = width(component, bold = false)

    private fun width(component: Component, bold: Boolean): Int {
        val isBold = when (component.decoration(TextDecoration.BOLD)) {
            TextDecoration.State.TRUE -> true
            TextDecoration.State.FALSE -> false
            TextDecoration.State.NOT_SET -> bold
        }
        val own = (component as? TextComponent)?.content().orEmpty().sumOf { (NARROW[it] ?: COMMON) + if (isBold) 1 else 0 }
        return own + component.children().sumOf { width(it, isBold) }
    }

    /** [lines] padded on the left with spaces so they line up as [align] says; unchanged for [SidebarAlign.LEFT]. */
    fun align(lines: List<Component>, align: SidebarAlign): List<Component> {
        if (align == SidebarAlign.LEFT || lines.isEmpty()) return lines
        val widths = lines.map(::width)
        val widest = widths.max()
        return lines.mapIndexed { index, line ->
            val gap = widest - widths[index]
            val pad = if (align == SidebarAlign.CENTER) gap / 2 else gap
            if (pad < SPACE) line else Component.text().append(padding(pad)).append(line).build()
        }
    }

    // Plain spaces are four pixels and bold ones five, so any width from twelve up is met exactly and
    // a smaller one to within the three pixels a plain space can miss by.
    private fun padding(pixels: Int): Component {
        val bold = (pixels % SPACE).takeIf { pixels >= it * BOLD_SPACE } ?: 0
        val plain = (pixels - bold * BOLD_SPACE) / SPACE
        val spaces = Component.text(" ".repeat(plain))
        if (bold == 0) return spaces
        return Component.text().append(spaces).append(Component.text(" ".repeat(bold), null, TextDecoration.BOLD)).build()
    }
}
