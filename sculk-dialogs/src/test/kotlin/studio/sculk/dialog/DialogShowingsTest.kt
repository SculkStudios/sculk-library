@file:OptIn(studio.sculk.annotation.SculkExperimental::class)

package studio.sculk.dialog

import net.kyori.adventure.key.Key
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

/** Which button presses reach a handler, whatever callbacks or custom clicks a client sends. */
class DialogShowingsTest {
    private val showings = DialogShowings()
    private val spec = dialog("Shop") {
        button("Buy 1")
        button("Buy 64")
    }
    private val key = Key.key("sculk_test", "rules-${UUID.randomUUID()}")

    @Test
    fun `only the first press of a showing runs, however many button callbacks the client sends`() {
        val showing = showings.begin(UUID.randomUUID())
        assertEquals(listOf(true, false, false), List(3) { showings.answer(showing) })
    }

    @Test
    fun `a press of an older showing runs nothing once the player is shown another`() {
        val player = UUID.randomUUID()
        val first = showings.begin(player)
        val second = showings.begin(player)
        assertFalse(showings.answer(first), "the first confirmation was replaced")
        assertTrue(showings.answer(second))
        assertFalse(showings.answer(first), "nor does it come back once the latest is answered")
    }

    @Test
    fun `a runtime that closed takes its showings with it and a new runtime starts with none`() {
        val player = UUID.randomUUID()
        val old = showings.begin(player).apply { onAnswer = { error("the old plugin's handler must never run") } }
        showings.clear()
        val reloaded = DialogShowings()
        val fresh = reloaded.begin(player)
        showings.press(old, DialogPress(null, 0, emptyMap()))
        assertNull(old.onAnswer, "the old handler is dropped, so the old plugin's classes can be collected")
        assertFalse(reloaded.answer(old), "the new runtime never answers a showing of the old one")
        assertTrue(reloaded.answer(fresh))
    }

    @Test
    fun `a showing that was closed or whose player left runs nothing`() {
        val player = UUID.randomUUID()
        val showing = showings.begin(player)
        showings.forget(player)
        assertFalse(showings.answer(showing))
    }

    @Test
    fun `a showing's handler runs once and is dropped when it is replaced, closed or the plugin disables`() {
        val player = UUID.randomUUID()
        val presses = mutableListOf<Int>()
        val first = showings.begin(player).apply { onAnswer = { press -> presses += press.button } }
        val second = showings.begin(player).apply { onAnswer = { press -> presses += press.button } }
        assertNull(first.onAnswer, "a replaced showing holds no handler")
        showings.press(first, DialogPress(null, 0, emptyMap()))
        showings.press(second, DialogPress(null, 1, emptyMap()))
        showings.press(second, DialogPress(null, 2, emptyMap()))
        assertEquals(listOf(1), presses)
        assertNull(second.onAnswer)

        val closed = showings.begin(player).apply { onAnswer = { press -> presses += press.button } }
        showings.forget(player)
        assertNull(closed.onAnswer)
        val disabled = showings.begin(player).apply { onAnswer = { press -> presses += press.button } }
        showings.clear()
        showings.press(disabled, DialogPress(null, 3, emptyMap()))
        assertNull(disabled.onAnswer)
        assertEquals(listOf(1), presses)
    }

    @Test
    fun `a registered dialog without placements answers only the player Sculk showed it to, once per showing`() {
        val shown = UUID.randomUUID()
        val stranger = UUID.randomUUID()
        val entry = RegisteredDialogs.Registered(spec, emptySet(), null)
        assertNull(RegisteredDialogs.admits(showings, stranger, key, entry), "never shown")
        showings.begin(shown, key)
        assertNull(RegisteredDialogs.admits(showings, stranger, key, entry), "shown to someone else")
        assertNotNull(RegisteredDialogs.admits(showings, shown, key, entry))
        assertNull(RegisteredDialogs.admits(showings, shown, key, entry), "a second press of the same showing")
    }

    @Test
    fun `a registered dialog's press counts only while it is the latest dialog shown`() {
        val player = UUID.randomUUID()
        val entry = RegisteredDialogs.Registered(spec, emptySet(), null)
        showings.begin(player, key)
        showings.begin(player)
        assertNull(RegisteredDialogs.admits(showings, player, key, entry))
        showings.begin(player, Key.key("sculk_test", "other"))
        assertNull(RegisteredDialogs.admits(showings, player, key, entry))
    }

    @Test
    fun `a registered dialog with placements answers every player, for its canPress gate to decide`() {
        val entry = RegisteredDialogs.Registered(spec, setOf(DialogPlacement.PAUSE_SCREEN), canPress = { false })
        assertNotNull(RegisteredDialogs.admits(showings, UUID.randomUUID(), key, entry))
        assertNotNull(RegisteredDialogs.admits(showings, UUID.randomUUID(), key, entry))
    }
}
