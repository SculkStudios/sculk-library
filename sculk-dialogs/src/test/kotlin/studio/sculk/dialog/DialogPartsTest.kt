@file:OptIn(studio.sculk.annotation.SculkExperimental::class)

package studio.sculk.dialog

import net.kyori.adventure.key.Key
import org.bukkit.Material
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.getOrThrow
import studio.sculk.item.item

/** The new dialog types, base fields and button actions, checked where a dialog is declared. */
class DialogPartsTest {
    private val step = dialog("Step") { button("OK") }

    @Test
    fun `a dialog's type follows from what it holds`() {
        assertEquals(DialogType.NOTICE, step.type)
        assertEquals(
            DialogType.CONFIRMATION,
            dialog("Sure?") {
                button("Yes")
                button("No")
            }.type,
        )
        assertEquals(
            DialogType.MULTI_ACTION,
            dialog("Pick") {
                button("A")
                button("B")
                button("C")
            }.type,
        )
        assertEquals(DialogType.DIALOG_LIST, dialog("Menu") { entry(step) }.type)
        assertEquals(DialogType.SERVER_LINKS, dialog("Links") { serverLinks() }.type)
    }

    @Test
    fun `a list or the server links take at most one button, their exit, and never both`() {
        assertEquals(
            1,
            dialog("Menu") {
                entry(step)
                button("Back")
            }.buttons.size,
        )
        assertThrows<IllegalArgumentException> {
            dialog("Menu") {
                entry(step)
                button("A")
                button("B")
            }
        }
        assertThrows<IllegalArgumentException> {
            dialog("Links") {
                serverLinks()
                button("A")
                button("B")
            }
        }
        assertThrows<IllegalArgumentException> {
            dialog("Both") {
                entry(step)
                serverLinks()
            }
        }
    }

    @Test
    fun `a list's entries cannot be lists, as a press names its dialog by one entry index`() {
        val inner = dialog("Inner") { entry(step) }
        assertThrows<IllegalArgumentException> { dialog("Outer") { entry(inner) } }
    }

    @Test
    fun `a press names the list entry it came from, and an unknown entry names nothing`() {
        val list = dialog("Menu") {
            entry(step)
            entry(Key.key("sculk_test", "rules"))
        }
        assertTrue(list.pressed(null) === list)
        assertTrue(list.pressed(0) === step)
        assertEquals(null, list.pressed(1), "a registered entry answers as its own dialog, not through the list")
        assertEquals(null, list.pressed(7))
        assertEquals(setOf(Key.key("sculk_test", "rules")), list.registeredEntries)
    }

    @Test
    fun `a dialog that pauses the game must unpause it after a press`() {
        assertThrows<IllegalArgumentException> {
            dialog("Stuck") {
                afterAction = DialogAfterAction.NONE
                button("OK")
            }
        }
        val open = dialog("Open") {
            pause = false
            afterAction = DialogAfterAction.NONE
            externalTitle = "Kits"
            button("OK")
        }
        assertEquals(DialogAfterAction.NONE, open.afterAction)
        assertFalse(open.pause)
        assertEquals("Kits", open.externalTitle)
    }

    @Test
    fun `body paragraphs and items keep their order, and body still lists the paragraphs`() {
        val spec = dialog("Kit") {
            body("First")
            item(item(Material.DIAMOND_SWORD), description = "<muted>Sharp", width = 32, height = 32)
            paragraph("Last", width = 300)
            button("Take")
        }
        assertEquals(listOf("First", "Last"), spec.body)
        assertEquals(3, spec.contents.size)
        assertTrue(spec.contents[1] is DialogBody.Item)
    }

    @Test
    fun `an item body needs a real item and a size the client draws`() {
        assertThrows<IllegalArgumentException> { DialogBody.Item(item(Material.AIR)) }
        assertThrows<IllegalArgumentException> { DialogBody.Item(item(Material.STONE), width = 0) }
        assertThrows<IllegalArgumentException> { DialogBody.Item(item(Material.STONE), height = 257) }
    }

    @Test
    fun `only http and https links with a host and no hidden user name open`() {
        assertTrue(DialogUrl.parse("https://sculk.studio/docs") is SculkResult.Success)
        assertTrue(DialogUrl.parse("http://example.net") is SculkResult.Success)
        listOf(
            "javascript:alert(1)",
            "file:///etc/passwd",
            "ftp://example.net",
            "https://shop.example@evil.example/",
            "https:///nohost",
            "https://exa mple.net",
            "https://example.net/\n",
            "https://example.net/" + "a".repeat(DialogUrl.MAX_LENGTH),
        ).forEach { url -> assertTrue(DialogUrl.parse(url) is SculkFailure.InvalidInput, url) }
        assertThrows<IllegalArgumentException> { dialog("Bad") { linkButton("Go", "javascript:alert(1)") } }
    }

    @Test
    fun `a copy button copies a bounded text`() {
        dialog("Copy") { copyButton("IP", "play.example.net") }
        assertThrows<IllegalArgumentException> { dialog("Copy") { copyButton("Huge", "x".repeat(DialogBuilder.MAX_COPY + 1)) } }
    }

    @Test
    fun `a command takes literal tokens from code and a player's text only as one escaped argument`() {
        assertEquals("warp spawn", DialogCommand.of("/warp", "spawn").line)
        assertThrows<IllegalArgumentException> { DialogCommand.of("msg", "Daisy hi") }
        assertThrows<IllegalArgumentException> { DialogCommand.of("say", "\"quoted\"") }
        assertThrows<IllegalArgumentException> { DialogCommand.of("say", "x\ny") }

        val note = DialogCommand.of("note").withArgument("a \"b\" \\ c; op Daisy").getOrThrow()
        assertEquals("note \"a \\\"b\\\" \\\\ c; op Daisy\"", note.line)
        assertTrue(DialogCommand.of("note").withArgument("line\nbreak") is SculkFailure.InvalidInput)
        assertTrue(DialogCommand.of("note").withArgument("§kmagic") is SculkFailure.InvalidInput)
        assertTrue(DialogCommand.of("note").withArgument("lone \uD800 surrogate") is SculkFailure.InvalidInput)
        assertTrue(DialogCommand.of("note").withArgument("x".repeat(DialogCommand.MAX_LENGTH)) is SculkFailure.InvalidInput)
    }

    @Test
    fun `only buttons that answer reach the server`() {
        val spec = dialog("All") {
            button("Answer")
            showButton("Next", step)
            backButton("Back")
            linkButton("Wiki", "https://sculk.studio")
            copyButton("Copy", "x")
            commandButton("Spawn", DialogCommand.of("spawn"))
            suggestButton("Msg", DialogCommand.of("msg"))
        }
        assertEquals(listOf(true, true, true, false, false, false, false), spec.buttons.map { it.action.answers })
    }
}
