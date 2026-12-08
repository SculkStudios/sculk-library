package studio.sculk.command.paper

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.event.HoverEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TextComponentArgumentTest {
    @Test
    fun `a component a sender wrote reaches others without any click, hover or insertion, however deep`() {
        val op = ClickEvent.runCommand("/op Mallory")
        val written = Component.text("Free diamonds").clickEvent(op).insertion("/op Mallory")
            .append(Component.text(" here").hoverEvent(HoverEvent.showText(Component.text("trust me"))).clickEvent(op))
            .append(Component.translatable("chat.type.text", Component.text("x").clickEvent(op), Component.text("y")))
        val expected = Component.text("Free diamonds")
            .append(Component.text(" here"))
            .append(Component.translatable("chat.type.text", Component.text("x"), Component.text("y")))
        assertEquals(expected, written.withoutInteraction())
    }
}
