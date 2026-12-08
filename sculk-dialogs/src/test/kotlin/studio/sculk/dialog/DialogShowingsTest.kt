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
    private val spec = dialog("Shop") {
        button("Buy 1")
        button("Buy 64")
    }
    private val key = Key.key("sculk_test", "rules-${UUID.randomUUID()}")

    @Test
    fun `only the first press of a showing runs, however many button callbacks the client sends`() {
        val showing = DialogShowings.begin(UUID.randomUUID())
        assertEquals(listOf(true, false, false), List(3) { DialogShowings.answer(showing) })
    }

    @Test
    fun `a press of an older showing runs nothing once the player is shown another`() {
        val player = UUID.randomUUID()
        val first = DialogShowings.begin(player)
        val second = DialogShowings.begin(player)
        assertFalse(DialogShowings.answer(first), "the first confirmation was replaced")
        assertTrue(DialogShowings.answer(second))
        assertFalse(DialogShowings.answer(first), "nor does it come back once the latest is answered")
    }

    @Test
    fun `a showing that was closed or whose player left runs nothing`() {
        val player = UUID.randomUUID()
        val showing = DialogShowings.begin(player)
        DialogShowings.forget(player)
        assertFalse(DialogShowings.answer(showing))
    }

    @Test
    fun `a showing's handler runs once and is dropped when it is replaced, closed or the plugin disables`() {
        val player = UUID.randomUUID()
        val presses = mutableListOf<Int>()
        val first = DialogShowings.begin(player).apply { onAnswer = { press -> presses += press.button } }
        val second = DialogShowings.begin(player).apply { onAnswer = { press -> presses += press.button } }
        assertNull(first.onAnswer, "a replaced showing holds no handler")
        DialogShowings.press(first, DialogPress(null, 0, emptyMap()))
        DialogShowings.press(second, DialogPress(null, 1, emptyMap()))
        DialogShowings.press(second, DialogPress(null, 2, emptyMap()))
        assertEquals(listOf(1), presses)
        assertNull(second.onAnswer)

        val closed = DialogShowings.begin(player).apply { onAnswer = { press -> presses += press.button } }
        DialogShowings.forget(player)
        assertNull(closed.onAnswer)
        val disabled = DialogShowings.begin(player).apply { onAnswer = { press -> presses += press.button } }
        DialogShowings.clear()
        DialogShowings.press(disabled, DialogPress(null, 3, emptyMap()))
        assertNull(disabled.onAnswer)
        assertEquals(listOf(1), presses)
    }

    @Test
    fun `a registered dialog without placements answers only the player Sculk showed it to, once per showing`() {
        val shown = UUID.randomUUID()
        val stranger = UUID.randomUUID()
        val entry = RegisteredDialogs.Registered(spec, emptySet(), null)
        assertNull(RegisteredDialogs.admits(stranger, key, entry), "never shown")
        DialogShowings.begin(shown, key)
        assertNull(RegisteredDialogs.admits(stranger, key, entry), "shown to someone else")
        assertNotNull(RegisteredDialogs.admits(shown, key, entry))
        assertNull(RegisteredDialogs.admits(shown, key, entry), "a second press of the same showing")
    }

    @Test
    fun `a registered dialog's press counts only while it is the latest dialog shown`() {
        val player = UUID.randomUUID()
        val entry = RegisteredDialogs.Registered(spec, emptySet(), null)
        DialogShowings.begin(player, key)
        DialogShowings.begin(player)
        assertNull(RegisteredDialogs.admits(player, key, entry))
        DialogShowings.begin(player, Key.key("sculk_test", "other"))
        assertNull(RegisteredDialogs.admits(player, key, entry))
    }

    @Test
    fun `a registered dialog with placements answers every player, for its canPress gate to decide`() {
        val entry = RegisteredDialogs.Registered(spec, setOf(DialogPlacement.PAUSE_SCREEN), canPress = { false })
        assertNotNull(RegisteredDialogs.admits(UUID.randomUUID(), key, entry))
        assertNotNull(RegisteredDialogs.admits(UUID.randomUUID(), key, entry))
    }
}
