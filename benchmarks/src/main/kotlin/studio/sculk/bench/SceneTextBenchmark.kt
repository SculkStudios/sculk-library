package studio.sculk.bench

import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.Blackhole
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import kotlinx.benchmark.TearDown
import org.bukkit.entity.Player
import studio.sculk.text.Text

/**
 * A per-viewer scene text redrawn after a change, as a scene does for each viewer of a shared text
 * display: one render per viewer with that viewer's placeholders, recording the tags it used. One
 * operation redraws the text for all 50 viewers.
 */
@State(Scope.Benchmark)
class SceneTextBenchmark {
    private lateinit var placeholders: BenchPlaceholders
    private lateinit var viewers: List<Player>
    private val text = Text.DEFAULT
    private val used = HashSet<String>()

    @Setup
    fun setUp() {
        placeholders = BenchPlaceholders()
        viewers = List(VIEWERS) { benchPlayer(it) }
        viewers.forEach { text.render(TEMPLATE, placeholders.registry.resolver(it)) }
    }

    @TearDown
    fun tearDown() = placeholders.close()

    @Benchmark
    fun redrawForEveryViewer(sink: Blackhole) {
        for (viewer in viewers) {
            used.clear()
            sink.consume(text.render(TEMPLATE, RecordingResolver(placeholders.registry.resolver(viewer), used)))
        }
    }

    private companion object {
        const val VIEWERS = 50
        const val TEMPLATE = "<primary>Welcome, <secondary><bench_name></secondary>!\n<muted>You have <value><bench_coins></value> coins"
    }
}
