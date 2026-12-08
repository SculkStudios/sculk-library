@file:OptIn(SculkExperimental::class)

package studio.sculk.dialog.testing

import org.bukkit.entity.Player
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.annotation.SculkExperimental
import studio.sculk.dialog.dialog
import java.lang.reflect.Proxy

class FakeDialogTest {
    private val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
        if (method.name == "getName") "Steve" else null
    } as Player

    private val done = dialog("<success>Saved") { button("OK") }

    @Test
    fun `a press runs the button's handler with the answers read as on a server`() {
        var saved: String? = "unset"
        val rename = dialog("Rename") {
            text("name", "Name", maxLength = 8)
            showButton("Save", done) { saved = it.text("name") }
            button("Cancel")
        }
        val fake = FakeDialog(rename, player)
        fake.press("Save", mapOf("name" to "Ada"))
        assertEquals("Ada", saved)
        assertSame(done, fake.next)
        fake.press("Save", mapOf("name" to "far too long a name"))
        assertNull(saved, "a value longer than the input allows reads as null")
        fake.press("Cancel")
        assertNull(fake.next)
        assertEquals(3, fake.responses.size)
    }

    @Test
    fun `pressing a button the server never hears, or one that does not exist, is refused`() {
        val links = dialog("Links") {
            linkButton("Store", "https://store.example")
            button("Close")
        }
        val fake = FakeDialog(links, player)
        assertThrows<IllegalArgumentException> { fake.press("Store") }
        assertThrows<IllegalArgumentException> { fake.press("Nope") }
        assertTrue(fake.responses.isEmpty())
    }

    @Test
    fun `a snapshot writes the title, body, inputs and buttons as their templates`() {
        val rename = dialog("Rename <pet>") {
            body("Pick a new name.")
            text("name", "Name")
            showButton("Save", done)
            backButton("Back")
        }
        val expected = """
            confirmation: Rename <pet>
              Pick a new name.
              text name: Name
              [Save] -> <success>Saved
              [Back] -> back
        """.trimIndent()
        assertEquals(expected, FakeDialog(rename, player).snapshot())
    }
}
