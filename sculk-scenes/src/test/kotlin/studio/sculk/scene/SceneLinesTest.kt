package studio.sculk.scene

import org.bukkit.entity.Display
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** Stacked hologram lines and pages built from text nodes. */
class SceneLinesTest {
    private fun texts(spec: SceneSpec): List<Pair<String, Float>> =
        spec.nodes.filterIsInstance<TextNode>().map { it.text to it.display.transform.translation.y }

    @Test
    fun `lines stack downward from the top, each styled alike`() {
        val board = scene {
            lines("board", listOf("A", "B", "C"), top = Vec3(0f, 1f, 0f), spacing = 0.25f) { billboard = Display.Billboard.VERTICAL }
        }
        assertEquals(listOf("board.0", "board.1", "board.2"), board.nodes.map { it.id })
        assertEquals(listOf("A" to 1f, "B" to 0.75f, "C" to 0.5f), texts(board))
        assertEquals(Display.Billboard.VERTICAL, board.requireNode("board.2").display.billboard)
    }

    @Test
    fun `fewer lines in a later spec remove the lines left over and keep the rest`() {
        val board = scene { lines("board", listOf("A", "B", "C")) }
        val shorter = board.with { lines("board", listOf("A", "Z")) }
        assertEquals(listOf("board.0", "board.1"), shorter.nodes.map { it.id })
        assertEquals(board.requireNode("board.0"), shorter.requireNode("board.0"), "an unchanged line is the same node, so nothing is sent")
    }

    @Test
    fun `pages count round and a line's own transform adds to its place`() {
        val pages = listOf(listOf("One"), listOf("Two", "Two b"))
        val third = scene {
            page("help", pages, page = 3) { transform = Transform(translation = Vec3(1f, 0f, 0f)) }
        }
        assertEquals(listOf("Two", "Two b"), third.nodes.map { (it as TextNode).text })
        assertEquals(Vec3(1f, -SceneBuilder.LINE_SPACING, 0f), third.requireNode("help.1").display.transform.translation)
        assertThrows<IllegalArgumentException> { scene { page("help", emptyList(), 0) } }
        assertThrows<IllegalArgumentException> { scene { lines("x", listOf("a"), spacing = 0f) } }
    }
}
