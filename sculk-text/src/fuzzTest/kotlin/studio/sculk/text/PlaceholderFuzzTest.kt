package studio.sculk.text

import com.code_intelligence.jazzer.junit.FuzzTest
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.TextComponent
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import studio.sculk.fuzz.text
import studio.sculk.fuzz.withinBudget

class PlaceholderFuzzTest {
    private val plain = PlainTextComponentSerializer.plainText()
    private val renderer = Text.DEFAULT

    @FuzzTest
    fun `player values print literally and never become actions`(input: ByteArray) {
        val value = text(input)
        val rendered = withinBudget { renderer.render("<primary>Hello <name>, <muted>welcome.", "name" to value) }
        check(plain.serialize(rendered) == "Hello $value, welcome.") { "The value was not printed literally: ${plain.serialize(rendered)}" }
        for (part in rendered.flatten()) {
            check(part.clickEvent() == null && part.hoverEvent() == null && part.insertion() == null) { "A value made an action: $part" }
            check(part is TextComponent) { "A value made a ${part.javaClass.simpleName}: $part" }
        }
    }

    private fun Component.flatten(): List<Component> = listOf(this) + children().flatMap { it.flatten() }
}
