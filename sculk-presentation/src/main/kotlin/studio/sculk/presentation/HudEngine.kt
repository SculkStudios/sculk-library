@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.presentation

import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.Style
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import java.util.UUID

/** What a surface rendered to; equal values mean nothing needs sending. */
internal sealed interface Shown {
    data class ActionBar(val text: Component) : Shown

    data class Bar(val title: Component, val progress: Float, val color: BossBar.Color, val overlay: BossBar.Overlay) : Shown

    data class TabList(val header: Component, val footer: Component) : Shown

    /** [numbers] holds the text at each line's right, or null where the line shows its score number in [numberStyle]. */
    data class Sidebar(
        val title: Component,
        val lines: List<Component>,
        val numbers: List<Component?> = lines.map { null },
        val numberStyle: Style? = null,
    ) : Shown

    data class Nametag(val prefix: Component, val suffix: Component) : Shown

    data class BelowName(val text: Component) : Shown
}

/** Where a HUD draws; the Paper implementation talks to the player, tests record. */
internal interface HudSink {
    fun actionBar(text: Component)

    fun bar(id: String, shown: Shown.Bar?)

    fun tabList(shown: Shown.TabList?)

    /**
     * Shows or, with null, removes the sidebar; false when another plugin's board holds the player and Sculk yields, or
     * when some of it did not reach them.
     */
    fun sidebar(shown: Shown.Sidebar?): Boolean

    /**
     * Whether nametags and below-name lines may differ per viewer. Then the engine passes a
     * [PerViewer] and calls on every render, and the sink compares what each viewer has.
     */
    val perViewer: Boolean get() = false

    /** Shows or removes the player's nametag; false while another plugin has them in a team. */
    fun nametag(shown: Shown.Nametag?, perViewer: PerViewer<NametagText>? = null): Boolean

    /** Shows or removes the player's below-name line; false while another plugin holds that slot. */
    fun belowName(shown: Shown.BelowName?, perViewer: PerViewer<Component>? = null): Boolean

    /** Gives [viewer] alone their own text around a nametag already shown; false as for [nametag], which then removed it. */
    fun nametagFor(viewer: BoardViewer, text: NametagText): Boolean = true

    /** Gives [viewer] alone their own text of a below-name line already shown; false as for [belowName], which then removed it. */
    fun belowNameFor(viewer: BoardViewer, text: Component): Boolean = true

    /** Lets go of whatever the HUD still holds once it closed or the player left. */
    fun release() {}
}

/** A template rendered, with the placeholder tags it resolved. */
internal class Rendered(val component: Component, val tags: Set<String>)

/** Renders templates for one viewer seeing the HUD's player; null when that viewer is not online. */
internal typealias ViewerRender = (viewer: UUID, template: String) -> Rendered?

/**
 * One player's HUD as a render graph: each surface remembers what it last sent and the
 * placeholder tags it used, and [wake] renders only what is dirty, due or newly shown or hidden. A render for
 * one viewer that fails is told to [failed], and leaves them the text for everyone until the surface draws again.
 * Not thread-safe: the driver calls it on the player's thread only.
 */
internal class HudEngine(
    layout: HudLayout,
    private val player: Player,
    private val render: (String) -> Rendered,
    private val sink: HudSink,
    private val renderFor: ViewerRender = { _, _ -> null },
    private val failed: (Exception) -> Unit = { throw it },
    private val sections: () -> List<SidebarSection> = { emptyList() },
) {
    private inner class State(val surface: Surface) {
        var sent: Shown? = null
        var tags: Set<String> = emptySet()
        var dirty = true
        var yielded = false
        var nextDue = 0L
        var lastSend = Long.MIN_VALUE / 2
        var shownBefore: Boolean? = null
        var nextFrame = Long.MAX_VALUE

        // Whether the last draw gave viewers their own text, which a viewer who appears then needs too.
        var relational = false

        // The sidebar sections this surface last drew, those whose conditions held.
        var sections: List<SidebarSection> = emptyList()

        // Each template's last render, and the tags marked since the last draw; null redraws every template.
        // A sidebar line whose tags did not change keeps its render: MiniMessage costs microseconds a line.
        val rendered = HashMap<String, Rendered>()
        var changed: MutableSet<String>? = null
    }

    private val states = layout.surfaces.map { State(it) }
    private val animations = layout.animations

    // The surfaces that redraw on a change to each tag, kept as tags are recorded; Manual surfaces never join.
    private val byTag = HashMap<String, MutableList<State>>()

    /** Marks the surfaces that used [tag], except `Manual` ones; true when any did, so the driver should wake. */
    fun mark(tag: String): Boolean {
        val hit = byTag[tag] ?: return false
        hit.forEach {
            it.dirty = true
            it.changed?.add(tag)
        }
        return true
    }

    fun markAll() {
        states.forEach {
            it.dirty = true
            it.changed = null
        }
    }

    /**
     * Renders the names this HUD shows for each of [viewers] alone, who appeared after they were drawn. A name that
     * is about to draw again includes them there. True when another plugin has taken a name over, so that the driver
     * wakes this engine, which then tries that name again as after any draw that yielded.
     */
    fun appeared(viewers: Collection<BoardViewer>): Boolean {
        var taken = false
        for (state in states) {
            if (!state.relational || state.dirty || state.sent == null) continue
            val used = HashSet<String>()
            val ours = viewers.all { viewer ->
                try {
                    drawFor(viewer, state.surface, used)
                } catch (failure: Exception) {
                    failed(failure)
                    true
                }
            }
            if (!ours) {
                yielded(state)
                taken = true
            }
            if (!state.tags.containsAll(used)) index(state, state.tags + used)
        }
        return taken
    }

    /** Draws the name [surface] for [viewer] alone, if they are still online; false when another plugin has taken it over. */
    private fun drawFor(viewer: BoardViewer, surface: Surface, used: MutableSet<String>): Boolean = when (surface) {
        is Surface.Nametag -> renderEach(viewer.id, listOf(surface.prefix, surface.suffix), used)
            ?.let { sink.nametagFor(viewer, NametagText(it[0], it[1])) }

        is Surface.BelowName -> renderEach(viewer.id, listOf(surface.text), used)?.let { sink.belowNameFor(viewer, it[0]) }

        else -> null
    } ?: true

    /** Renders what needs it at tick [now]; returns the tick of the next wake that time alone requires, or null. */
    fun wake(now: Long): Long? {
        var next: Long? = null
        fun due(at: Long) {
            next = next?.let { minOf(it, at) } ?: at
        }
        for (state in states) {
            val surface = state.surface
            val visible = surface.showWhen?.invoke(player) ?: true
            if (surface is Surface.Sidebar && visible && restack(state)) due(now + CONDITION_CHECK)
            val flipped = state.shownBefore != visible
            val interval = (surface.update as? Update.Every)?.ticks
            val framed = now >= state.nextFrame
            val timed = (interval != null && now >= state.nextDue) || framed
            val fading = surface is Surface.ActionBar && visible && now - state.lastSend >= ACTION_BAR_RESEND
            if (state.dirty || timed || flipped || fading || (state.sent == null && visible)) {
                // A Manual action bar is resent as it was, so the fade never re-renders its placeholders.
                val unchanged = fading && !state.dirty && !flipped && state.sent != null && surface.update == Update.Manual
                // A timer, a fade or a reappearance renders every template again: their values may have moved unsignalled.
                if (timed || flipped || fading) state.changed = null
                when {
                    !visible -> hide(state)
                    unchanged -> resend(state, now)
                    else -> draw(state, now, force = fading)
                }
                state.shownBefore = visible
                if (interval != null && now >= state.nextDue) state.nextDue = now + interval
            }
            interval?.let { due(state.nextDue) }
            // The animations this surface last showed decide when its next frame is due.
            state.nextFrame = nextFrame(state.tags, now)
            if (state.nextFrame != Long.MAX_VALUE && visible) due(state.nextFrame)
            if (surface.showWhen != null) due(now + CONDITION_CHECK)
            if (surface is Surface.ActionBar && visible) due(state.lastSend + ACTION_BAR_RESEND)
            if (state.dirty) due(now + YIELD_RETRY)
        }
        return next
    }

    // Runs at every wake of every surface, so it allocates nothing, and nothing at all for a layout without animations.
    private fun nextFrame(tags: Set<String>, now: Long): Long {
        if (animations.isEmpty()) return Long.MAX_VALUE
        var next = Long.MAX_VALUE
        for (tag in tags) animations[tag]?.let { next = minOf(next, it.nextFrame(now)) }
        return next
    }

    /** Removes everything this HUD shows. */
    fun close() {
        // The sidebar goes last: releasing its board shows the main board, which must no longer
        // carry this player's nametag and below-name line by then.
        states.sortedBy { it.surface is Surface.Sidebar }.forEach { hide(it) }
    }

    private fun draw(state: State, now: Long, force: Boolean) {
        val tags = HashSet<String>()
        val changed = state.changed
        fun text(template: String): Component {
            val last = state.rendered[template]
            val current = if (last != null && changed != null && last.tags.none(changed::contains)) {
                last
            } else {
                render(template).also { state.rendered[template] = it }
            }
            tags += current.tags
            return current.component
        }
        val shown: Shown = when (val surface = state.surface) {
            is Surface.ActionBar -> Shown.ActionBar(text(surface.text))

            is Surface.Bar -> Shown.Bar(
                text(surface.title),
                surface.progress?.invoke(player)?.coerceIn(0f, 1f) ?: 1f,
                surface.color,
                surface.overlay,
            )

            is Surface.TabList -> Shown.TabList(text(surface.header), text(surface.footer))

            is Surface.Sidebar -> {
                val own = surface.lines.mapIndexed { index, line -> SidebarLine(line, surface.numbers.getOrNull(index)) }
                val stacked = SidebarSection.stack(own, state.sections)
                val lines = SidebarWidths.align(stacked.map { text(it.text) }, surface.align)
                Shown.Sidebar(text(surface.title), lines, stacked.map { line -> line.number?.let(::text) }, surface.numberStyle)
            }

            is Surface.Nametag -> Shown.Nametag(text(surface.prefix), text(surface.suffix))

            is Surface.BelowName -> Shown.BelowName(text(surface.text))
        }
        state.dirty = false
        state.changed = HashSet()
        // Per-viewer renders record the tags they used too, so a relational change marks this surface.
        val viewerTags = HashSet<String>()
        try {
            val perViewer = sink.perViewer && (shown is Shown.Nametag || shown is Shown.BelowName)
            if (!state.yielded && shown == state.sent && !force && !perViewer) return
            when (shown) {
                is Shown.ActionBar -> sink.actionBar(shown.text)

                is Shown.Bar -> sink.bar((state.surface as Surface.Bar).id, shown)

                is Shown.TabList -> sink.tabList(shown)

                // Another plugin holds the board, team or slot, or not all of it arrived: stay dirty and try again later.
                is Shown.Sidebar -> if (!sink.sidebar(shown)) return yielded(state)

                is Shown.Nametag -> {
                    val surface = state.surface as Surface.Nametag
                    val each = if (perViewer) {
                        ViewerText(tags, viewerTags, listOf(surface.prefix, surface.suffix)) { NametagText(it[0], it[1]) }
                    } else {
                        null
                    }
                    if (!sink.nametag(shown, each)) return yielded(state)
                    state.relational = each?.relational == true
                }

                is Shown.BelowName -> {
                    val surface = state.surface as Surface.BelowName
                    val each = if (perViewer) ViewerText(tags, viewerTags, listOf(surface.text)) { it[0] } else null
                    if (!sink.belowName(shown, each)) return yielded(state)
                    state.relational = each?.relational == true
                }
            }
            state.yielded = false
            state.sent = shown
            state.lastSend = now
        } catch (failure: Exception) {
            // Some of it may have arrived, so what was sent before is no longer what the player has.
            state.yielded = true
            throw failure
        } finally {
            val used = if (viewerTags.isEmpty()) tags else tags + viewerTags
            if (used != state.tags) index(state, used)
        }
    }

    /**
     * Renders [templates] for each viewer with the relational placeholders of the pair. When the
     * first viewer's render uses no tag beyond [shared], the one used for everyone, every viewer sees
     * the shared text and no further render is made.
     */
    private inner class ViewerText<T : Any>(
        private val shared: Set<String>,
        private val used: MutableSet<String>,
        private val templates: List<String>,
        private val build: (List<Component>) -> T,
    ) : PerViewer<T> {
        /** Whether viewers have their own text; null until one has been rendered. */
        var relational: Boolean? = null
            private set

        override fun forViewer(viewer: UUID): T? {
            if (relational == false) return null
            val tags = HashSet<String>()
            val rendered = try {
                renderEach(viewer, templates, tags) ?: return null
            } catch (failure: Exception) {
                failed(failure)
                return null
            } finally {
                used += tags
            }
            if (relational == null) relational = !shared.containsAll(tags)
            return if (relational == true) build(rendered) else null
        }
    }

    /** [templates] rendered for [viewer], adding the tags they used to [used]; null when that viewer is not online. */
    private fun renderEach(viewer: UUID, templates: List<String>, used: MutableSet<String>): List<Component>? = templates.map { template ->
        val rendered = renderFor(viewer, template) ?: return null
        used += rendered.tags
        rendered.component
    }

    /**
     * Marks the sidebar dirty when the sections that show changed since it last drew; true when any section
     * has a condition, which then needs checking again within a second.
     */
    private fun restack(state: State): Boolean {
        val all = sections()
        if (all.isEmpty() && state.sections.isEmpty()) return false
        val showing = all.filter { it.showWhen?.invoke(player) ?: true }
        if (showing != state.sections) {
            state.sections = showing
            state.rendered.clear()
            state.dirty = true
        }
        return all.any { it.showWhen != null }
    }

    private fun index(state: State, tags: Set<String>) {
        if (state.surface.update != Update.Manual) {
            for (tag in state.tags - tags) {
                val users = byTag[tag] ?: continue
                users.remove(state)
                if (users.isEmpty()) byTag.remove(tag)
            }
            for (tag in tags - state.tags) byTag.getOrPut(tag) { ArrayList<State>(1) }.add(state)
        }
        state.tags = tags
    }

    private fun resend(state: State, now: Long) {
        val sent = state.sent as? Shown.ActionBar ?: return
        sink.actionBar(sent.text)
        state.lastSend = now
    }

    private fun hide(state: State) {
        // A queued native sidebar may still be waiting for assignment when hidden.
        if (state.sent == null && !(state.yielded && state.surface is Surface.Sidebar)) return
        state.yielded = false
        state.dirty = false
        when (val surface = state.surface) {
            is Surface.ActionBar -> sink.actionBar(Component.empty())
            is Surface.Bar -> sink.bar(surface.id, null)
            is Surface.TabList -> sink.tabList(null)
            is Surface.Sidebar -> sink.sidebar(null)
            is Surface.Nametag -> sink.nametag(null)
            is Surface.BelowName -> sink.belowName(null)
        }
        state.sent = null
    }

    private fun yielded(state: State) {
        state.yielded = true
        state.dirty = true
    }

    private companion object {
        const val ACTION_BAR_RESEND = 40L
        const val CONDITION_CHECK = 20L
        const val YIELD_RETRY = 20L
    }
}
