package studio.sculk.text

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextDecoration
import net.kyori.adventure.text.minimessage.Context
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.Tag
import net.kyori.adventure.text.minimessage.tag.resolver.ArgumentQueue
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class CompiledTemplateTest {
    private val theme = Theme.DEFAULT

    // The stock MiniMessage turns compiling on; an equal one built separately keeps every render a full parse.
    private val compiled = Text(theme)
    private val parsed = Text(theme, MiniMessage.builder().build())

    private val templates = listOf(
        "plain text",
        "<primary>Coins <value><coins></value>",
        "<muted>Name <secondary><name>",
        "<coins>",
        "<red><bold><coins></bold> left",
        "<coins> and <coins> again, <name>",
        "<hover:show_text:'<green>static'>hover <coins></hover>",
        "<click:run_command:'/pay <name>'><name></click>",
        "<gradient:#8B7CF6:#5EC4D6>Sculk</gradient> <coins>",
        "<rainbow>all <coins> of it",
        "<transition:red:blue:0.5><name></transition> <coins>",
        "<warning>Event <muted>tick <tick>",
        "<primary>a<reset><coins><italic>b",
        "<!italic><coins>",
        "<lang:block.minecraft.stone>: <coins>",
        "<shadow:red><coins></shadow>",
        "x<newline><coins>",
        "<b>bold <i>both <coins></i></b> <u><name></u>",
        "<insert:'<coins>'>insert</insert> <coins>",
        "<font:uniform><coins></font>",
        "<color:#ff0000><coins></color:#ff0000><coins>",
        "<value><coins></value><muted><name>",
        "<coins:short>",
    )

    private fun values(coins: Any?, name: String, tick: Long): TagResolver = TagResolver.resolver(
        TagResolver.resolver("coins") { arguments, _ ->
            val short = arguments.hasNext() && arguments.pop().value() == "short"
            Tag.selfClosingInserting(Component.text(if (short) "${coins}k" else "$coins", NamedTextColor.GOLD))
        },
        Placeholder.unparsed("name", name),
        Placeholder.component("tick", Component.text(tick).decorate(TextDecoration.BOLD)),
    )

    @Test
    fun `a compiled template renders exactly what a full parse renders, every time its values change`() {
        for (template in templates) {
            for (round in 0 until 4) {
                val resolver = values(coins = 1500 + round, name = "Steve<red>$round", tick = round * 7L)
                assertRendersAlike(parsed.render(template, resolver), compiled.render(template, resolver), "$template, render $round")
            }
        }
    }

    @Test
    fun `plain text values are spliced in exactly as a full parse compacts them, whatever their content`() {
        val contents = listOf("Steve", "1250", " padded ", "a b", "<red>not markup", "x", "\n", "  ", "", "􀀀", "glyph")
        val spliced = templates + listOf(
            "<name><coins>",
            "<primary><name></primary><primary><coins>",
            "<name> <coins> <name>",
            "􀀀 <name>",
            "<name>",
            "<muted>[<secondary><name></secondary>] <value><coins>",
            "<bold><name></bold><bold><coins></bold>",
        )
        for (template in spliced) {
            for ((round, content) in contents.withIndex()) {
                val other = contents[(round + 3) % contents.size]
                val resolver = TagResolver.resolver(
                    Placeholder.unparsed("name", content),
                    Placeholder.component("coins", Component.text(other)),
                    Placeholder.component("tick", Component.text(round)),
                )
                assertRendersAlike(parsed.render(template, resolver), compiled.render(template, resolver), "$template with '$content'")
            }
        }
    }

    @Test
    fun `a value that is not plain text after plain ones is still compacted as a full parse compacts it`() {
        val template = "<primary>Hi <name>, <coins> coins"
        val values = listOf<Component>(
            Component.text("Alex"),
            Component.text("Alex", NamedTextColor.RED),
            Component.text("Alex").append(Component.text("!")),
            Component.translatable("block.minecraft.stone"),
            Component.text("Alex"),
        )
        for (value in values) {
            val resolver = TagResolver.resolver(Placeholder.component("name", value), Placeholder.unparsed("coins", "12"))
            assertRendersAlike(parsed.render(template, resolver), compiled.render(template, resolver), value.toString())
        }
    }

    @Test
    fun `a template whose tags a later resolver claims differently is parsed in full for it`() {
        val template = "<primary>Hi <name>, <coins>"
        val first = values(coins = 1, name = "Alex", tick = 0)
        assertRendersAlike(parsed.render(template, first), compiled.render(template, first))
        val withoutCoins = Placeholder.unparsed("name", "Alex")
        assertRendersAlike(parsed.render(template, withoutCoins), compiled.render(template, withoutCoins))
    }

    @Test
    fun `a placeholder inside a gradient is parsed with it, as the gradient colours each letter`() {
        val template = "<gradient:red:blue>Hello <name></gradient>"
        for (name in listOf("A", "Steve", "Somebody long")) {
            val resolver = Placeholder.unparsed("name", name)
            assertRendersAlike(parsed.render(template, resolver), compiled.render(template, resolver))
        }
    }

    @Test
    fun `a placeholder inside hover text is parsed with the hover`() {
        val template = "<hover:show_text:'Coins <coins>'>hover</hover>"
        for (coins in 1..3) {
            val resolver = values(coins, "Alex", 0)
            assertRendersAlike(parsed.render(template, resolver), compiled.render(template, resolver))
        }
    }

    @Test
    fun `a tag that is not a plain value, such as a style or parsed text, keeps the template on full parses`() {
        val styled = TagResolver.resolver("accent", Tag.styling(NamedTextColor.AQUA))
        val nested = Placeholder.parsed("inner", "<red>red</red>")
        for (round in 0 until 3) {
            assertRendersAlike(
                parsed.render("<accent>x <inner>", TagResolver.resolver(styled, nested)),
                compiled.render("<accent>x <inner>", TagResolver.resolver(styled, nested)),
            )
        }
    }

    @Test
    fun `a resolver that reports a bad argument fails as it does on a full parse`() {
        val strict = TagResolver.resolver("needs") { arguments, context ->
            Tag.selfClosingInserting(Component.text(arguments.popOr("an argument").value()))
        }
        assertRendersAlike(parsed.render("<needs:a>", strict), compiled.render("<needs:a>", strict))
        val plainFailure = runCatching { parsed.render("<needs>", strict) }.exceptionOrNull()
        val compiledFailure = runCatching { compiled.render("<needs>", strict) }.exceptionOrNull()
        assertEquals(plainFailure?.let { it::class }, compiledFailure?.let { it::class })
    }

    @Test
    fun `each render asks the resolver again, so a live value is never stale`() {
        val calls = AtomicInteger()
        val live = object : TagResolver {
            override fun resolve(name: String, arguments: ArgumentQueue, ctx: Context): Tag? =
                if (name == "live") Tag.selfClosingInserting(Component.text(calls.incrementAndGet())) else null

            override fun has(name: String): Boolean = name == "live"
        }
        val rendered = (1..5).map { compiled.render("<primary>n <live>", live) }
        assertEquals(5, rendered.toSet().size)
    }

    @Test
    fun `a nested parse through the context sees this render's tags`() {
        val wrap = TagResolver.resolver("wrap") { _, context -> Tag.selfClosingInserting(context.deserialize("<yellow>[<name>]")) }
        for (name in listOf("A", "B")) {
            val resolver = TagResolver.resolver(wrap, Placeholder.unparsed("name", name))
            assertRendersAlike(parsed.render("<wrap> said hi", resolver), compiled.render("<wrap> said hi", resolver))
        }
    }

    @Test
    fun `an unclosed tag renders as a full parse renders it`() {
        val resolver = values(coins = 3, name = "Alex", tick = 0)
        assertRendersAlike(parsed.render("<red>unclosed <coins", resolver), compiled.render("<red>unclosed <coins", resolver))
        assertRendersAlike(parsed.render("<red>open <coins>", resolver), compiled.render("<red>open <coins>", resolver))
    }

    // Adventure 5 compares a gradient's virtual component by identity, so two parses of one template are never equal; their trees are.
    private fun assertRendersAlike(expected: Component, actual: Component, message: String? = null) {
        assertEquals(expected.toString(), actual.toString(), message)
    }
}
