package studio.sculk.scene

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.UUID

class ViewerTextTemplateTest {
    private class Recording : ViewerText {
        val sent = mutableListOf<Pair<UUID, Component>>()
        override val viewers: Set<UUID> = emptySet()

        override fun send(viewer: UUID, text: Component) {
            sent += viewer to text
        }

        override fun close() = Unit
    }

    @Test
    fun `a template is sent with its values as text, never as markup`() {
        val text = Recording()
        val viewer = UUID.randomUUID()
        text.send(viewer, "<green>Hello <who>", mapOf("who" to "<bold>Alex"))
        val (to, component) = text.sent.single()
        assertEquals(viewer, to)
        assertEquals("Hello <bold>Alex", PlainTextComponentSerializer.plainText().serialize(component))
    }
}
