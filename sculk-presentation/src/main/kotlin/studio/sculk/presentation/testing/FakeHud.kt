@file:OptIn(SculkInternal::class)

package studio.sculk.presentation.testing

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
import org.bukkit.entity.Player
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.presentation.AnimationResolver
import studio.sculk.presentation.HudEngine
import studio.sculk.presentation.HudLayout
import studio.sculk.presentation.HudSink
import studio.sculk.presentation.NametagText
import studio.sculk.presentation.PerViewer
import studio.sculk.presentation.Rendered
import studio.sculk.presentation.Shown
import studio.sculk.presentation.SidebarSection
import studio.sculk.text.RecordingResolver
import studio.sculk.text.Text

/**
 * A [HudLayout] shown to [player] without a server, for tests of what a HUD shows: it renders through
 * the same engine as `Huds`, with [placeholders] and [text], and [snapshot] writes every surface as
 * plain text for a golden test.
 *
 * ```kotlin
 * val hud = FakeHud(layout, player, placeholders)
 * assertEquals("action bar: Coins 10", hud.snapshot().lines().first())
 * ```
 *
 * It keeps its own clock in ticks: [advance] moves it, which redraws surfaces on an interval and checks
 * `showWhen` conditions as the server would. It hears no placeholder changes; call [refresh] after one.
 * No other player sees the HUD here, so a nametag and below-name line render once, as everyone's, never
 * with relational placeholders, and a sidebar never yields to another plugin's board. Not thread-safe;
 * drive it from the test's thread.
 */
@SculkExperimental
public class FakeHud(
    private val layout: HudLayout,
    public val player: Player,
    private val placeholders: PlaceholderRegistry? = null,
    private val text: Text = Text.DEFAULT,
) {
    private val shown = Recorder()
    private val sections = ArrayList<SidebarSection>()
    private val engine = HudEngine(layout, player, ::render, shown) { sections }
    private var now = 0L

    init {
        engine.wake(now)
    }

    /** The ticks the HUD's clock has advanced. */
    public val ticks: Long get() = now

    /** The action bar shown now, or null. */
    public val actionBar: Component? get() = shown.actionBar

    /** The boss bars shown now, by id, as their titles. */
    public val bars: Map<String, Component> get() = shown.bars.mapValues { it.value.title }

    /** The sidebar's title and lines shown now, title first; empty when none shows. */
    public val sidebar: List<Component> get() = shown.sidebar?.let { listOf(it.title) + it.lines }.orEmpty()

    /** Renders every surface again, as `PlayerHud.refresh` does, for after a placeholder changed. */
    public fun refresh() {
        engine.markAll()
        engine.wake(now)
    }

    /** Moves the clock on by [ticks], redrawing what an interval or a condition asks for on the way. */
    public fun advance(ticks: Long) {
        require(ticks >= 0) { "the clock only moves forward" }
        val until = now + ticks
        while (now < until) {
            now++
            engine.wake(now)
        }
    }

    /**
     * Adds [section] to this HUD's sidebar as `Huds.section` does for every HUD, drawn on the next [advance] or
     * [refresh]; closing the handle removes it. Throws [IllegalArgumentException] for an id already added.
     */
    public fun section(section: SidebarSection): SculkHandle {
        require(sections.none { it.id == section.id }) { "the sidebar section '${section.id}' is already added" }
        sections += section
        return SculkHandle.once { sections.remove(section) }
    }

    /** Removes everything the HUD shows, as closing it does. */
    public fun close() {
        engine.close()
    }

    /**
     * Every surface shown now as plain text, one per line in a fixed order: the action bar, the boss
     * bars by id, the tab list, the sidebar with its lines indented, each followed by ` | ` and its number when it
     * shows one, the nametag and the below-name line. Alignment padding shows as the spaces it adds.
     */
    public fun snapshot(): String = buildList {
        shown.actionBar?.let { add("action bar: ${plain(it)}") }
        shown.bars.toSortedMap().forEach { (id, bar) ->
            add("bar $id: ${plain(bar.title)} (${bar.progress}, ${bar.color}, ${bar.overlay})")
        }
        shown.tabList?.let { add("tab list: ${plain(it.header)} / ${plain(it.footer)}") }
        shown.sidebar?.let { sidebar ->
            add("sidebar: ${plain(sidebar.title)}")
            sidebar.lines.forEachIndexed { index, line ->
                val number =
                    sidebar.numbers.getOrNull(index)?.let { " | ${plain(it)}" }
                        ?: sidebar.numberStyle?.let { " | ${sidebar.lines.size - index}" }
                add("  ${plain(line)}${number.orEmpty()}")
            }
        }
        shown.nametag?.let { add("nametag: ${plain(it.prefix)} | ${plain(it.suffix)}") }
        shown.belowName?.let { add("below name: ${plain(it.text)}") }
    }.joinToString("\n")

    override fun toString(): String = "FakeHud(${player.name}, ticks=$now)"

    private fun render(template: String): Rendered {
        val used = HashSet<String>()
        lateinit var resolver: TagResolver
        val animated = AnimationResolver(layout.animations, text, { now }) { resolver }
        resolver = RecordingResolver(TagResolver.resolver(animated, placeholders?.resolver(player) ?: TagResolver.empty()), used)
        return Rendered(text.render(template, resolver), used)
    }

    private fun plain(component: Component): String = PlainTextComponentSerializer.plainText().serialize(component)

    private class Recorder : HudSink {
        var actionBar: Component? = null
        val bars = LinkedHashMap<String, Shown.Bar>()
        var tabList: Shown.TabList? = null
        var sidebar: Shown.Sidebar? = null
        var nametag: Shown.Nametag? = null
        var belowName: Shown.BelowName? = null

        override fun actionBar(text: Component) {
            actionBar = text.takeUnless { it == Component.empty() }
        }

        override fun bar(id: String, shown: Shown.Bar?) {
            if (shown == null) bars.remove(id) else bars[id] = shown
        }

        override fun tabList(shown: Shown.TabList?) {
            tabList = shown
        }

        override fun sidebar(shown: Shown.Sidebar?): Boolean {
            sidebar = shown
            return true
        }

        override fun nametag(shown: Shown.Nametag?, perViewer: PerViewer<NametagText>?): Boolean {
            nametag = shown
            return true
        }

        override fun belowName(shown: Shown.BelowName?, perViewer: PerViewer<Component>?): Boolean {
            belowName = shown
            return true
        }
    }
}
