package studio.sculk.bench

import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.Param
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import kotlinx.benchmark.TearDown
import net.kyori.adventure.text.Component
import studio.sculk.presentation.HudEngine
import studio.sculk.presentation.HudSink
import studio.sculk.presentation.NametagText
import studio.sculk.presentation.PerViewer
import studio.sculk.presentation.Rendered
import studio.sculk.presentation.Shown
import studio.sculk.presentation.hud
import studio.sculk.text.Text
import studio.sculk.text.Theme

/**
 * One player's HUD render graph, as its driver wakes it on the player's thread: an action bar, a boss
 * bar, the tab list and an eight-line sidebar over four placeholders. [idleTick] is a wake in which
 * nothing changed (every 40th resends the action bar, which the client would fade), [oneTagChanged]
 * one in which a placeholder the boss bar and one sidebar line use changed, as a ticking counter does,
 * and [everythingDirty] a full redraw, as `refresh()` asks for.
 */
@State(Scope.Benchmark)
class HudBenchmark {
    /** `compiled` renders through Sculk's compiled templates; `parsed` parses every template in full, as before them. */
    @Param("compiled", "parsed")
    lateinit var templates: String

    private lateinit var placeholders: BenchPlaceholders
    private lateinit var engine: HudEngine
    private val sink = CountingSink()
    private var tick = 0L

    @Setup
    fun setUp() {
        placeholders = BenchPlaceholders()
        val text = Text(Theme.DEFAULT, miniMessage(templates))
        val player = benchPlayer(1)
        val layout = hud {
            actionBar("<primary>Coins <bench_coins>")
            bar("event", "<warning>Event tick <bench_tick>", progress = { 0.5f })
            tabList("<primary>Sculk <muted>· <bench_online> online", "<muted>play.example.net")
            sidebar(
                "<gradient:#8B7CF6:#5EC4D6>Sculk</gradient>",
                "<muted>Name <secondary><bench_name>",
                "<muted>Coins <value><bench_coins></value>",
                "<muted>Online <value><bench_online></value>",
                "",
                "<muted>Rank <secondary>Member",
                "<muted>Tick <value><bench_tick></value>",
                "",
                "<primary>play.example.net",
            )
        }
        engine = HudEngine(layout, player, { template ->
            val used = HashSet<String>()
            Rendered(text.render(template, RecordingResolver(placeholders.registry.resolver(player), used)), used)
        }, sink)
        engine.wake(tick)
    }

    @TearDown
    fun tearDown() = placeholders.close()

    @Benchmark
    fun idleTick(): Long? = engine.wake(++tick)

    @Benchmark
    fun oneTagChanged(): Long? {
        placeholders.tick = ++tick
        engine.mark("bench_tick")
        return engine.wake(tick)
    }

    @Benchmark
    fun everythingDirty(): Long? {
        engine.markAll()
        return engine.wake(++tick)
    }

    /** Draws nothing; counts what would have been sent so the work cannot be optimised away. */
    private class CountingSink : HudSink {
        var sent = 0L

        override fun actionBar(text: Component) {
            sent++
        }

        override fun bar(id: String, shown: Shown.Bar?) {
            sent++
        }

        override fun tabList(shown: Shown.TabList?) {
            sent++
        }

        override fun sidebar(shown: Shown.Sidebar?): Boolean {
            sent++
            return true
        }

        override fun nametag(shown: Shown.Nametag?, perViewer: PerViewer<NametagText>?): Boolean = true

        override fun belowName(shown: Shown.BelowName?, perViewer: PerViewer<Component>?): Boolean = true
    }
}
