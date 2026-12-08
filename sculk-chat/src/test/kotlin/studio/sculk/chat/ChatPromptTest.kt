package studio.sculk.chat

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.time.Duration

/** What a chat message does to an open chat prompt, without a server. */
class ChatPromptTest {
    private val plain = PlainTextComponentSerializer.plainText()

    private fun refusal(reply: ChatReply): String = plain.serialize((reply as ChatReply.Refused).message)

    @Test
    fun `free text is answered trimmed, within the length, after the check`() {
        val prompt = chatPrompt("Name?") {
            maxLength = 8
            check { if (it.startsWith("x")) "<danger><text> starts with x" else null }
        }
        assertEquals(ChatReply.Answer("Daisy"), prompt.read("  Daisy "))
        assertEquals("That is not an answer here.", refusal(prompt.read("far too long")))
        assertEquals("That is not an answer here.", refusal(prompt.read("   ")))
        assertEquals("xy starts with x", refusal(prompt.read("xy")))
    }

    @Test
    fun `a refusal shows the answer as text, never as markup`() {
        val prompt = chatPrompt("Name?") { check { "<danger>no: <text>" } }
        assertEquals("no: <red>hi", refusal(prompt.read("<red>hi")))
    }

    @Test
    fun `the cancel word cancels in any case, and none can be set`() {
        assertSame(ChatReply.Cancel, chatPrompt("Name?").read("CANCEL"))
        assertEquals(ChatReply.Answer("cancel"), chatPrompt("Name?") { cancelWord = null }.read("cancel"))
    }

    @Test
    fun `a choice is answered by its number or its value and nothing else`() {
        val prompt = chatPrompt("Colour?") {
            choice("<red>Red", "red")
            choice("<blue>Blue", "blue")
        }
        assertEquals(ChatReply.Answer("blue"), prompt.read("2"))
        assertEquals(ChatReply.Answer("red"), prompt.read("RED"))
        assertTrue(prompt.read("3") is ChatReply.Refused)
        assertTrue(prompt.read("green") is ChatReply.Refused)
    }

    @Test
    fun `a prompt refuses settings it cannot honour`() {
        assertThrows<IllegalArgumentException> { chatPrompt("x") { maxLength = 300 } }
        assertThrows<IllegalArgumentException> { chatPrompt("x") { timeout = Duration.ZERO } }
        assertThrows<IllegalArgumentException> {
            chatPrompt("x") {
                choice("a", "same")
                choice("b", "same")
            }
        }
    }
}
