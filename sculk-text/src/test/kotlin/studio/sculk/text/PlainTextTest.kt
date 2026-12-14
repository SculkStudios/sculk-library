package studio.sculk.text

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.ClickEvent
import net.kyori.adventure.text.format.NamedTextColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental

@OptIn(SculkExperimental::class)
class PlainTextTest {
    @Test
    fun `plain text keeps the words of every child and drops styles and events`() {
        val line = Component.text("Balance: ", NamedTextColor.GOLD)
            .append(Component.text("12").clickEvent(ClickEvent.runCommand("/balance")))
            .append(Component.text(" coins"))
        assertEquals("Balance: 12 coins", line.toPlainText())
    }

    @Test
    fun `plain text of a rendered template shows a value's markup as typed`() {
        assertEquals("Hi <red>Admin", "<primary>Hi <name>".mm("name" to "<red>Admin").toPlainText())
    }

    @Test
    fun `plain text of an untranslated component is its key`() {
        assertEquals("shop.bought", Component.translatable("shop.bought").toPlainText())
    }
}
