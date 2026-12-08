package studio.sculk.bench

import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.Param
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import kotlinx.benchmark.TearDown
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.entity.Player
import studio.sculk.text.Text
import studio.sculk.text.Theme
import studio.sculk.text.ThemeStyle

/**
 * Rendering cost for the two templates every plugin sends most: a short themed line with values,
 * a gradient header, and a line of registered placeholders resolved for a player, as a HUD, menu
 * title or scene text renders it. The template cache is warm, as on a running server.
 */
@State(Scope.Benchmark)
class TextBenchmark {
    /** `compiled` renders through Sculk's compiled templates; `parsed` gives Text its own MiniMessage, so every render parses in full. */
    @Param("compiled", "parsed")
    lateinit var templates: String

    private lateinit var text: Text
    private lateinit var placeholders: BenchPlaceholders
    private lateinit var player: Player

    @Setup
    fun setUp() {
        text = Text(Theme.DEFAULT.with("header", ThemeStyle.Gradient(listOf("#8B7CF6", "#5EC4D6"))), miniMessage(templates))
        placeholders = BenchPlaceholders()
        player = benchPlayer(7)
        render()
        header()
        withPlaceholders()
    }

    @TearDown
    fun tearDown() = placeholders.close()

    @Benchmark
    fun render(): Component = text.render("<primary>Sent <value><amount></value> coins to <secondary><player>.", "amount" to 1_250, "player" to "Steve")

    @Benchmark
    fun header(): Component = text.render("<header>Shop</header> <muted>page <page> of <pages>", "page" to 2, "pages" to 9)

    @Benchmark
    fun withPlaceholders(): Component {
        val resolver: TagResolver = placeholders.registry.resolver(player)
        return text.render("<primary><bench_name> <muted>· <value><bench_coins></value> coins · <bench_online> online", resolver)
    }

    /**
     * Adventure alone on the line [render] draws, its theme styles written out as colours: what is
     * left of [render]'s cost is Sculk's own (theme expansion, the cache lookup, placeholder checks).
     */
    @Benchmark
    fun adventureBaseline(): Component = MINI_MESSAGE.deserialize(
        "<#8B7CF6>Sent <#F5F5F5><amount></#F5F5F5> coins to <#5EC4D6><player>.",
        Placeholder.unparsed("amount", "1250"),
        Placeholder.unparsed("player", "Steve"),
    )

    private companion object {
        val MINI_MESSAGE: MiniMessage = MiniMessage.miniMessage()
    }
}
