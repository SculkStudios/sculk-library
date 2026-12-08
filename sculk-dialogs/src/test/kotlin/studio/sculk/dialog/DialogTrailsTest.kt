@file:OptIn(studio.sculk.annotation.SculkExperimental::class)

package studio.sculk.dialog

import net.kyori.adventure.key.Key
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

/** The back-stack of a multi-step dialog, and the showings that keep its steps in order. */
class DialogTrailsTest {
    private val showings = DialogShowings()
    private val press = DialogPress(null, 0, emptyMap())
    private val trails = DialogTrails()
    private val shown = mutableListOf<String>()

    private fun step(name: String) = DialogTrails.Step { shown += name }

    // What a show button does once its press is let through: begin the next showing, from the answered one.
    private fun forward(player: UUID, from: DialogShowings.Showing?, name: String): DialogShowings.Showing =
        showings.begin(player).also { trails.shown(it, step(name), from) }

    @Test
    fun `back returns through the steps a player took, newest first`() {
        val player = UUID.randomUUID()
        val first = forward(player, null, "first")
        assertTrue(showings.answer(first, press))
        val second = forward(player, first, "second")
        assertTrue(showings.answer(second, press))
        val third = forward(player, second, "third")
        assertTrue(showings.answer(third, press))
        trails.back(third)?.show(third)
        assertEquals(listOf("second"), shown)
    }

    @Test
    fun `a forged press of an earlier step is refused, so its back and next run nothing`() {
        val player = UUID.randomUUID()
        val first = forward(player, null, "first")
        assertTrue(showings.answer(first, press))
        val second = forward(player, first, "second")
        assertEquals(false, showings.answer(first, press), "the first step was answered and replaced")
        assertNull(trails.back(first), "nor does a stale showing reach the trail")
        assertTrue(showings.answer(second, press))
        assertNotNull(trails.back(second))
    }

    @Test
    fun `a dialog shown any other way starts the trail again`() {
        val player = UUID.randomUUID()
        val first = forward(player, null, "first")
        showings.answer(first, press)
        forward(player, first, "second")
        val unrelated = forward(player, null, "unrelated")
        showings.answer(unrelated, press)
        assertNull(trails.back(unrelated))
    }

    @Test
    fun `closing, leaving or disabling forgets the trail`() {
        val player = UUID.randomUUID()
        val first = forward(player, null, "first")
        showings.answer(first, press)
        val second = forward(player, first, "second")
        trails.forget(player)
        showings.answer(second, press)
        assertNull(trails.back(second))

        val again = forward(player, null, "again")
        showings.answer(again, press)
        val next = forward(player, again, "next")
        trails.clear()
        assertNull(trails.back(next))
    }

    @Test
    fun `going back keeps the steps further behind, and the trail is bounded`() {
        val player = UUID.randomUUID()
        var at = forward(player, null, "0")
        repeat(DialogTrails.MAX_DEPTH + 5) { index ->
            showings.answer(at, press)
            at = forward(player, at, "${index + 1}")
        }
        var backs = 0
        while (true) {
            showings.answer(at, press)
            val previous = trails.back(at) ?: break
            backs++
            at = showings.begin(player).also { trails.shown(it, previous, from = at, back = true) }
        }
        assertEquals(DialogTrails.MAX_DEPTH, backs)
    }

    @Test
    fun `a list's registered entries answer through the list's showing, once`() {
        val player = UUID.randomUUID()
        val rules = Key.key("sculk_test", "rules-${UUID.randomUUID()}")
        val faq = Key.key("sculk_test", "faq-${UUID.randomUUID()}")
        showings.begin(player, setOf(rules, faq))
        assertNotNull(showings.answerRegistered(player, faq, press))
        assertNull(showings.answerRegistered(player, rules, press), "the list was answered through its other entry")
    }
}
