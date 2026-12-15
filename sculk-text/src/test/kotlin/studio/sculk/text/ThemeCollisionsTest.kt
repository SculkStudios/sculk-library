package studio.sculk.text

import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import studio.sculk.annotation.SculkExperimental
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(SculkExperimental::class)
class ThemeCollisionsTest {
    private val plain = PlainTextComponentSerializer.plainText()
    private val warnings = CopyOnWriteArrayList<String>()
    private val text = Text(Theme.DEFAULT).withCollisionWarnings(warnings::add)

    @Test
    fun `collisions lists the placeholder names that are also theme styles in the order given`() {
        assertEquals(setOf("value", "muted"), Theme.DEFAULT.collisions(listOf("player", "value", "amount", "muted")))
        assertEquals(emptySet<String>(), Theme.DEFAULT.collisions(listOf("player", "amount")))
        assertEquals(emptySet<String>(), Theme.EMPTY.collisions(listOf("value")))
    }

    @Test
    fun `a template that loses a style to a placeholder warns once in development mode naming the style`() {
        val template = "<muted>Points: <value>high</value>"
        repeat(3) { assertEquals("Points: 7high</value>", plain.serialize(text.render(template, "value" to 7))) }
        assertEquals(1, warnings.size)
        assertEquals(
            "Template \"$template\" uses the theme style <value>, but a placeholder of the same name fills it, so the style " +
                "is not applied. Rename the placeholder to keep the style.",
            warnings.single(),
        )
    }

    @Test
    fun `a placeholder named like a style the template does not use warns about nothing`() {
        text.render("<muted>Points: <points>", "points" to 5, "value" to 7)
        text.render("<muted>Points: <points>", "points" to 5)
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `a renderer derived with another theme keeps reporting collisions`() {
        val themed = text.withTheme(Theme.of("accent" to ThemeStyle.Solid("#112233")))
        themed.render("<accent><name>", "accent" to "Steve")
        assertEquals(1, warnings.size)
    }
}
