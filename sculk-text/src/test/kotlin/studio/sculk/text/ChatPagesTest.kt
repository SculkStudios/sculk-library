@file:OptIn(SculkExperimental::class)

package studio.sculk.text

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.getOrThrow

class ChatPagesTest {
    private val plain = PlainTextComponentSerializer.plainText()
    private val pages = ChatPages((1..20).map { "Warp $it" }, perPage = 8)

    private fun turn(page: Int): TextAction = TextActions.run("/warps", "${page + 1}").getOrThrow()

    private fun lines(page: Int): List<String> = plain.serialize(
        pages.render(page, Component.text("Warps"), ::turn) {
            Component.text(it)
        },
    ).lines()

    @Test
    fun `a page shows its entries between the title and a footer naming the page`() {
        val first = lines(0)
        assertEquals(listOf("Warps") + (1..8).map { "Warp $it" }, first.dropLast(1))
        assertTrue(first.last().trim().startsWith("Page 1 of 3"), first.last())
        assertTrue(first.last().trim().endsWith("Next »"), first.last())
        assertEquals(listOf("Warp 17", "Warp 18", "Warp 19", "Warp 20"), lines(2).drop(1).dropLast(1))
    }

    @Test
    fun `the arrows lead to the neighbouring pages and only where one exists`() {
        val footer = pages.render(1, null, ::turn) { Component.text(it) }.children().last()
        assertEquals(listOf(turn(0).event, turn(2).event), footer.children().mapNotNull { it.clickEvent() })
        val last = pages.render(2, null, ::turn) { Component.text(it) }.children().last()
        assertEquals(listOf(turn(1).event), last.children().mapNotNull { it.clickEvent() })
    }

    @Test
    fun `the page number is centred on the chat line`() {
        val footer = pages.render(1, null, ::turn) { Component.text(it) }.children().last()
        val parts = footer.children().map { (it as TextComponent).content() }
        val widths = GlyphWidths.DEFAULT
        val before = widths.width(parts[0]) + widths.width(parts[1])
        val middle = widths.width(parts[2])
        val centre = before + middle / 2
        assertTrue(
            kotlin.math.abs(centre - GlyphWidths.CHAT_WIDTH / 2) <= widths.width(' '),
            "centre at $centre of ${GlyphWidths.CHAT_WIDTH}",
        )
    }

    @Test
    fun `one page has no footer, an empty list is one page, and a page past the end shows the last`() {
        val one = ChatPages(listOf("a"), perPage = 8)
        assertEquals("a", plain.serialize(one.render(0, null, { null }) { Component.text(it) }))
        assertEquals(1, ChatPages(emptyList<String>()).count)
        assertEquals(listOf("Warp 17", "Warp 18", "Warp 19", "Warp 20"), pages.entries(9))
        assertNull(ChatPages(emptyList<String>()).entries(0).firstOrNull())
        assertThrows<IllegalArgumentException> { ChatPages(listOf(1), perPage = 0) }
    }
}
