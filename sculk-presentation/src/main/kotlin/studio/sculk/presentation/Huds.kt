@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.presentation

import io.papermc.paper.scoreboard.numbers.NumberFormat
import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import net.kyori.adventure.title.Title
import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import org.bukkit.scoreboard.Criteria
import org.bukkit.scoreboard.DisplaySlot
import org.bukkit.scoreboard.Objective
import org.bukkit.scoreboard.Scoreboard
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PaperProbes
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.requireSameOption
import studio.sculk.paper.service
import studio.sculk.placeholder.PlaceholderChange
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.text.RecordingResolver
import studio.sculk.text.Text
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.logging.Level

/**
 * The [Huds] of [runtime]'s plugin: made on the first call, the same instance on every later one, and
 * closed with the runtime, which ends every HUD. Templates render with [placeholders] and [text],
 * `Text.DEFAULT` unless the first call gave one; a later call naming a different one throws
 * [IllegalStateException].
 */
@SculkStable
public fun Huds(runtime: PaperRuntime, placeholders: PlaceholderRegistry? = null, text: Text? = null): Huds =
    huds(runtime, placeholders, text, null)

/**
 * The [Huds] of [runtime]'s plugin, as `Huds(runtime, placeholders, text)`, whose sidebars, nametags
 * and below-name lines [boards] draws instead of the server's scoreboards, such as `PacketBoards` from
 * `sculk-presentation-packets`, which works on Folia too. Only the first call decides the boards.
 */
@SculkExperimental
public fun Huds(runtime: PaperRuntime, placeholders: PlaceholderRegistry?, text: Text?, boards: HudBoards): Huds =
    huds(runtime, placeholders, text, boards)

private fun huds(runtime: PaperRuntime, placeholders: PlaceholderRegistry?, text: Text?, boards: HudBoards?): Huds {
    val huds = runtime.service(Huds::class) {
        Huds(runtime.plugin, runtime.ownerTasks, runtime.scope.resources, placeholders, text ?: Text.DEFAULT, boards)
    }
    requireSameOption("Huds", "placeholders", placeholders, huds.placeholders)
    requireSameOption("Huds", "text", text, huds.text)
    requireSameOption("Huds", "boards", boards, huds.boards)
    return huds
}

/**
 * Shows [HudLayout]s, one per player, and redraws each surface only when a placeholder it used
 * changed, its interval came round or its condition flipped (ADR-0030). Every HUD ends when its
 * player leaves or the runtime closes.
 *
 * Thread-safe. A HUD runs on its player's thread: the main thread on Paper, the player's region on
 * Folia and Canvas.
 */
@SculkStable
public class Huds internal constructor(
    private val plugin: Plugin,
    internal val tasks: OwnerTasks,
    scope: ResourceScope,
    internal val placeholders: PlaceholderRegistry?,
    internal val text: Text,
    internal val boards: HudBoards? = null,
) {
    private val huds = ConcurrentHashMap<UUID, PlayerHud>()
    private val listener = JoinAndQuit()

    // The layout every joining player is shown; a new default replaces it, and only its own handle clears it.
    private val joining = AtomicReference<HudLayout?>()
    internal val names = NameBoards(tasks)

    // The rules choosing each player's layout, replacing the joining default while set.
    private val ruling = AtomicReference<HudRules?>()

    // Players who turned their HUD off: read from their data on join, written there on the player's thread.
    private val hidden = ConcurrentHashMap.newKeySet<UUID>()
    private val hiddenKey = NamespacedKey(plugin, "hud_hidden")

    // Read on every player's thread at each wake; written rarely, as modules add and remove their lines.
    private val sections = CopyOnWriteArrayList<SidebarSection>()

    @Volatile private var closed = false

    init {
        plugin.server.pluginManager.registerEvents(listener, plugin)
        placeholders?.onChange(::route)
        if (SCOREBOARDS) names.sweep()
        scope.onClose {
            closed = true
            // One HUD that cannot be removed must not leave every later player's bars and boards behind.
            for (hud in huds.values.toList()) {
                try {
                    hud.close()
                } catch (failure: RuntimeException) {
                    plugin.logger.log(Level.WARNING, "Could not remove ${hud.player.name}'s HUD", failure)
                }
            }
            HandlerList.unregisterAll(listener)
        }
    }

    /**
     * Whether this `Huds` can draw a sidebar, nametags and below-name lines: on Paper and Canvas, and
     * on Folia only with boards that do not need the server's scoreboards (ADR-0023).
     */
    public val sidebarAvailable: Boolean get() = SCOREBOARDS || boards != null

    /**
     * Shows [layout] to [player], replacing any HUD of this `Huds` they had, from any thread. A
     * layout with a sidebar, nametag or below-name line on a server without scoreboards, and with
     * no other boards, returns [SculkFailure.UnsupportedCapability] and shows nothing.
     */
    public fun show(player: Player, layout: HudLayout): SculkResult<PlayerHud> {
        unsupported(layout)?.let { return it }
        val hud = PlayerHud(this, plugin, player, layout, text, placeholders)
        huds.put(player.uniqueId, hud)?.close()
        hud.start()
        return SculkResult.success(hud)
    }

    /**
     * Shows [layout] to every player online now and to each player who joins, from any thread, until the
     * returned handle closes or this `Huds` does; leaving ends a player's HUD as always. A later default
     * replaces this one for players who join after it. [show] still gives one player another layout, which
     * they keep until they rejoin. Closing the handle stops showing [layout] to joining players and closes
     * the HUDs of it still open. Fails as [show] does, showing nothing.
     */
    @SculkExperimental
    @JvmName("showByDefault")
    public fun default(layout: HudLayout): SculkResult<SculkHandle> {
        unsupported(layout)?.let { return it }
        joining.set(layout)
        plugin.server.onlinePlayers.filter { it.uniqueId !in hidden }.forEach { show(it, layout) }
        return SculkResult.success(
            SculkHandle.once {
                joining.compareAndSet(layout, null)
                huds.values.filter { it.layout === layout }.forEach(PlayerHud::close)
            },
        )
    }

    /**
     * Shows each player the layout [rules] choose for them, from any thread, until the returned handle closes or
     * this `Huds` does: on join, on a world change, and every [recheckTicks] ticks for permissions and conditions,
     * which no event announces. A player no rule matches sees no HUD of these rules; a player who [hide]s theirs
     * sees none. Rules replace any [default] while they apply. Closing the handle closes the HUDs the rules
     * showed. Fails as [show] does for any rule's layout, showing nothing.
     */
    @SculkExperimental
    public fun rules(rules: HudRules, recheckTicks: Long = DEFAULT_RECHECK_TICKS): SculkResult<SculkHandle> {
        require(recheckTicks >= 1) { "rules are checked every tick at most, not every $recheckTicks" }
        rules.rules.firstNotNullOfOrNull { unsupported(it.layout) }?.let { return it }
        ruling.set(rules)
        plugin.server.onlinePlayers.forEach { player -> tasks.onEntity(player) { apply(player) } }
        recheck(rules, recheckTicks)
        return SculkResult.success(
            SculkHandle.once {
                if (ruling.compareAndSet(rules, null)) {
                    val layouts = rules.rules.map { it.layout }
                    huds.values.filter { hud -> layouts.any { it === hud.layout } }.forEach(PlayerHud::close)
                }
            },
        )
    }

    private fun recheck(rules: HudRules, every: Long) {
        tasks.onGlobal(delayTicks = every) {
            if (closed || ruling.get() !== rules) return@onGlobal
            plugin.server.onlinePlayers.forEach { player -> tasks.onEntity(player) { apply(player) } }
            recheck(rules, every)
        }
    }

    // Player thread only: shows the layout the rules choose, leaving a HUD that is already it untouched.
    private fun apply(player: Player) {
        val rules = ruling.get() ?: return
        if (closed || !player.isOnline) return
        val current = huds[player.uniqueId]
        val ruled = current?.takeIf { hud -> rules.rules.any { it.layout === hud.layout } }
        val chosen = if (player.uniqueId in hidden) null else rules.layoutFor(player)
        when {
            chosen == null -> ruled?.close()
            current?.layout !== chosen -> show(player, chosen)
        }
    }

    /**
     * Turns [player]'s HUD off, from any thread: it closes, and neither [rules] nor [default] show them one until
     * [unhide]. Remembered in the player's data across rejoins and restarts. [show] still shows one when asked.
     */
    @SculkExperimental
    public fun hide(player: Player) {
        hidden += player.uniqueId
        tasks.onEntity(player) {
            player.persistentDataContainer.set(hiddenKey, PersistentDataType.BYTE, 1)
            huds[player.uniqueId]?.close()
        }
    }

    /** Turns [player]'s HUD back on, from any thread, showing what the rules or the default would show them. */
    @SculkExperimental
    public fun unhide(player: Player) {
        hidden -= player.uniqueId
        tasks.onEntity(player) {
            player.persistentDataContainer.remove(hiddenKey)
            welcome(player)
        }
    }

    /** Whether [player] turned their HUD off with [hide]. */
    @SculkExperimental
    public fun isHidden(player: Player): Boolean = player.uniqueId in hidden

    // Player thread only: what a player sees when they join or unhide.
    private fun welcome(player: Player) {
        if (player.uniqueId in hidden) return
        if (ruling.get() != null) apply(player) else joining.get()?.let { show(player, it) }
    }

    /**
     * Adds [section]'s lines to the sidebar of every HUD of this `Huds`, now and later, from any thread, until the
     * returned handle closes; see [SidebarSection] for how sections stack. Lets several modules of a plugin share
     * one sidebar without knowing each other's layouts. Throws [IllegalArgumentException] for an id already added.
     */
    @SculkExperimental
    public fun section(section: SidebarSection): SculkHandle {
        synchronized(sections) {
            require(sections.none { it.id == section.id }) { "the sidebar section '${section.id}' is already added" }
            sections += section
        }
        huds.values.forEach(PlayerHud::restack)
        return SculkHandle.once {
            if (sections.remove(section)) huds.values.forEach(PlayerHud::restack)
        }
    }

    /** The sections added with [section] and not yet removed, in the order they were added. */
    @SculkExperimental
    public val sidebarSections: List<SidebarSection> get() = sections.toList()

    // Iterating a copy-on-write list reads a snapshot, so each wake reads without copying.
    internal val liveSections: List<SidebarSection> get() = sections

    private fun unsupported(layout: HudLayout): SculkFailure? {
        val needsBoard = layout.surfaces.firstOrNull { it is Surface.Sidebar || it is Surface.Nametag || it is Surface.BelowName }
        if (sidebarAvailable || needsBoard == null) return null
        return SculkFailure.UnsupportedCapability(
            needsBoard::class.simpleName ?: "Scoreboard",
            "Folia has no scoreboards; sculk-presentation-packets draws them with packets",
        )
    }

    /**
     * Shows [title] and [subtitle], templates rendered with this `Huds`'s placeholders, to [player]
     * once, from any thread; it shows on the player's next tick at the latest and the client fades
     * it after [times]. A title belongs to no HUD and needs none.
     */
    public fun title(player: Player, title: String, subtitle: String = "", times: Title.Times = Title.DEFAULT_TIMES) {
        showTitle(player, title, subtitle, TagResolver.empty(), times)
    }

    /**
     * Shows [title] and [subtitle] as [title] above does, with [values] as placeholders in both, never
     * parsed as markup: `huds.title(player, "<primary>Welcome", "<muted><address>", mapOf("address" to address))`.
     */
    @SculkExperimental
    public fun title(player: Player, title: String, subtitle: String, values: Map<String, Any?>, times: Title.Times = Title.DEFAULT_TIMES) {
        showTitle(player, title, subtitle, text.placeholders(values), times)
    }

    private fun showTitle(player: Player, title: String, subtitle: String, values: TagResolver, times: Title.Times) {
        val show = {
            val resolver = TagResolver.resolver(values, placeholders?.resolver(player) ?: TagResolver.empty())
            player.showTitle(Title.title(text.render(title, resolver), text.render(subtitle, resolver), times))
        }
        tasks.onEntity(player, action = show)
    }

    /** Clears [player]'s title, from any thread. */
    public fun clearTitle(player: Player) {
        tasks.onEntity(player) { player.clearTitle() }
    }

    /** The HUD [player] has from this `Huds`, if any. */
    public fun hud(player: Player): PlayerHud? = huds[player.uniqueId]

    internal fun ended(hud: PlayerHud) {
        huds.remove(hud.player.uniqueId, hud)
    }

    private fun route(change: PlaceholderChange) {
        val tag = change.key.tag
        when (change) {
            is PlaceholderChange.Everyone -> huds.values.forEach { it.signal(tag) }

            is PlaceholderChange.Audience -> huds[change.uniqueId]?.signal(tag)

            is PlaceholderChange.Relation -> {
                huds[change.viewer]?.signal(tag)
                // Boards draw the target's name per viewer, so the target's HUD renders the pair again.
                if (boards != null && change.target != change.viewer) huds[change.target]?.signal(tag)
            }
        }
    }

    private inner class JoinAndQuit : Listener {
        @EventHandler
        fun onJoin(event: PlayerJoinEvent) {
            val player = event.player
            if (player.persistentDataContainer.has(hiddenKey, PersistentDataType.BYTE)) {
                hidden += player.uniqueId
            } else {
                hidden -=
                    player.uniqueId
            }
            welcome(player)
        }

        @EventHandler
        fun onWorld(event: PlayerChangedWorldEvent) {
            apply(event.player)
        }

        @EventHandler
        fun onQuit(event: PlayerQuitEvent) {
            hidden -= event.player.uniqueId
            huds[event.player.uniqueId]?.left()
        }
    }
}

private const val DEFAULT_RECHECK_TICKS = 100L

// Decided by class, because probing with a write would itself be refused off the main thread on Paper.
// Folia and Canvas are regionized; Folia throws on every scoreboard write, and Canvas restores them but
// checks that each runs on the global tick.
private val REGIONIZED: Boolean by lazy { PaperProbes.classExists("io.papermc.paper.threadedregions.RegionizedServer") }
private val SCOREBOARDS: Boolean by lazy { !REGIONIZED || PaperProbes.classExists("io.canvasmc.canvas.region.RegionTickData") }

/** One player's HUD. [refresh] redraws everything; [close] removes it. */
@SculkStable
public class PlayerHud internal constructor(
    private val huds: Huds,
    private val plugin: Plugin,
    public val player: Player,
    internal val layout: HudLayout,
    private val text: Text,
    private val placeholders: PlaceholderRegistry?,
) {
    private val sink: HudSink = PaperSink(huds.tasks, player, huds.names).let { native ->
        huds.boards?.let { BoardSink(native, it.open(player, ::refresh)) } ?: native
    }
    private val engine = HudEngine(layout, player, ::render, sink, ::renderFor) { huds.liveSections }
    private val start = System.nanoTime()
    private var pending: Long? = null

    // Tags changed since the last hop to the player's thread, and whether that hop is scheduled.
    private val signalled = ConcurrentHashMap.newKeySet<String>()
    private val signalling = AtomicBoolean()

    // Every tag a render of this HUD has asked for, so a change to any other costs no task. Written on
    // the player's thread before the value is read, so a change racing that read is still delivered.
    @Volatile private var watched: Set<String> = emptySet()

    @Volatile public var isOpen: Boolean = true
        private set

    /** Redraws every surface on the player's next tick, as for a `Manual` update. */
    public fun refresh() {
        onPlayer {
            engine.markAll()
            wakeAt(now())
        }
    }

    /** Removes everything the HUD shows and ends it. */
    public fun close() {
        if (!isOpen) return
        isOpen = false
        huds.ended(this)
        // Refused only while the plugin disables outside a shutdown: nothing of the HUD runs on the player's
        // thread again then, and bars left up would stay until the player relogs.
        huds.tasks.onEntity(player, refused = ::remove, action = ::remove)
    }

    private fun remove() {
        try {
            engine.close()
        } finally {
            sink.release()
        }
    }

    // The engine notices on its next wake that the sections changed and redraws only the sidebar.
    internal fun restack() {
        onPlayer { if (isOpen) wakeAt(now()) }
    }

    internal fun start() {
        onPlayer { wakeAt(now()) }
    }

    internal fun signal(tag: String) {
        if (!isOpen || tag !in watched) return
        signalled += tag
        // One hop per tick however many tags change, from whichever thread changed them; it draws the marks at once.
        if (signalling.compareAndSet(false, true)) {
            huds.tasks.onEntity(player, delayTicks = 1, refused = { signalling.set(false) }) { drawSignalled() }
        }
    }

    private fun drawSignalled() {
        signalling.set(false)
        if (!isOpen) return
        var marked = false
        val tags = signalled.iterator()
        while (tags.hasNext()) {
            if (engine.mark(tags.next())) marked = true
            tags.remove()
        }
        if (marked) run(now())
    }

    // The player has gone: nothing can be sent and the server drops their bars, but their board stays
    // registered for nametag copies and their name's teams and scores live on shared boards.
    internal fun left() {
        isOpen = false
        huds.ended(this)
        huds.names.forget(player.name)
        sink.release()
    }

    private fun render(template: String): Rendered {
        val used = HashSet<String>()
        val values = placeholders?.resolver(player) ?: TagResolver.empty()
        lateinit var resolver: TagResolver
        val animated = AnimationResolver(layout.animations, text, ::now) { resolver }
        resolver = RecordingResolver(TagResolver.resolver(animated, values), used, ::watch)
        return Rendered(text.render(template, resolver), used)
    }

    // The resolver for the pair adds relational placeholders, such as an ally or enemy colour.
    private fun renderFor(viewer: UUID, template: String): Rendered? {
        val registry = placeholders ?: return null
        val other = plugin.server.getPlayer(viewer) ?: return null
        val used = HashSet<String>()
        return Rendered(text.render(template, RecordingResolver(registry.resolver(other, player), used, ::watch)), used)
    }

    private fun watch(tag: String) {
        if (tag !in watched) watched = watched + tag
    }

    /** At most one wake pending; an earlier request schedules an earlier one. Player thread only. */
    private fun wakeAt(tick: Long) {
        if (!isOpen) return
        pending?.let { if (it <= tick) return }
        pending = tick
        val delay = (tick - now()).coerceAtLeast(1)
        // Refused only while the plugin disables, when its scope closes every HUD.
        huds.tasks.onEntity(player, delayTicks = delay, refused = { pending = null }) { run(tick) }
    }

    private fun run(tick: Long) {
        if (pending == tick) pending = null
        if (!isOpen) return
        engine.wake(now())?.let(::wakeAt)
    }

    private fun now(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) / MILLIS_PER_TICK

    private fun onPlayer(action: () -> Unit) {
        huds.tasks.onEntity(player, action = action)
    }

    private companion object {
        const val MILLIS_PER_TICK = 50L
    }
}

/**
 * Draws on a real player. Scoreboard writes go to the global region on Canvas, which requires them
 * there, and run inline on Paper; assigning the player's board stays on the player's thread.
 */
private class PaperSink(private val tasks: OwnerTasks, private val player: Player, private val names: NameBoards) : HudSink {
    private val bars = HashMap<String, BossBar>()

    // Written on the global tick on Canvas and read on the player's thread.
    @Volatile private var board: Scoreboard? = null

    @Volatile private var objective: Objective? = null

    @Volatile private var previous: Scoreboard? = null

    @Volatile private var creating = false

    @Volatile private var latest: Shown.Sidebar? = null

    // What fill last wrote and into which objective; touched only where scoreboard writes run.
    private var filled: Shown.Sidebar? = null
    private var filledInto: Objective? = null

    override fun actionBar(text: Component) {
        player.sendActionBar(text)
    }

    override fun bar(id: String, shown: Shown.Bar?) {
        val existing = bars[id]
        if (shown == null) {
            existing?.let { player.hideBossBar(it) }
            bars.remove(id)
            return
        }
        if (existing == null) {
            val bar = BossBar.bossBar(shown.title, shown.progress, shown.color, shown.overlay)
            bars[id] = bar
            player.showBossBar(bar)
            return
        }
        if (existing.name() != shown.title) existing.name(shown.title)
        if (existing.progress() != shown.progress) existing.progress(shown.progress)
        if (existing.color() != shown.color) existing.color(shown.color)
        if (existing.overlay() != shown.overlay) existing.overlay(shown.overlay)
    }

    override fun tabList(shown: Shown.TabList?) {
        player.sendPlayerListHeaderAndFooter(shown?.header ?: Component.empty(), shown?.footer ?: Component.empty())
    }

    override fun sidebar(shown: Shown.Sidebar?): Boolean {
        if (shown == null) {
            release()
            return true
        }
        latest = shown
        val main = Bukkit.getScoreboardManager().mainScoreboard
        val current = player.scoreboard
        val ours = board
        // The lease: take the player's board only from the main board, never from another plugin's.
        if (current !== main && current !== ours) {
            board = null
            objective = null
            return false
        }
        if (ours == null) {
            if (!creating) create(main)
            return true
        }
        // Created on the global tick but not yet handed to the player, or reset to the main board since.
        if (current === main) onPlayer { if (board === ours && player.scoreboard === main) player.scoreboard = ours }
        writes { objective?.let { made -> latest?.let { fill(made, it) } } }
        return true
    }

    // A scoreboard team is the same for every viewer, so the native path never draws per viewer.
    override fun nametag(shown: Shown.Nametag?, perViewer: PerViewer<NametagText>?): Boolean = names.nametag(player.name, shown)

    override fun belowName(shown: Shown.BelowName?, perViewer: PerViewer<Component>?): Boolean = names.belowName(player.name, shown?.text)

    // Canvas requires creating the board, like every scoreboard write, on the global tick.
    private fun create(main: Scoreboard) {
        creating = true
        previous = main
        writes {
            // Cleared even when a write throws, or this HUD would never try to make a sidebar again.
            try {
                val created = Bukkit.getScoreboardManager().newScoreboard
                val made = created.registerNewObjective(OBJECTIVE, Criteria.DUMMY, latest?.title ?: Component.empty())
                made.setDisplaySlot(DisplaySlot.SIDEBAR)
                latest?.let { fill(made, it) }
                names.adopt(created)
                objective = made
                board = created
                onPlayer { if (board === created && player.scoreboard === main) player.scoreboard = created }
            } finally {
                creating = false
            }
        }
    }

    private fun fill(objective: Objective, shown: Shown.Sidebar) {
        // Reading a score's name or format back converts it from the server's text each time, so lines unchanged
        // since the last fill of this objective are skipped without asking.
        val before = filled?.takeIf { filledInto === objective }
        filled = shown
        filledInto = objective
        if (before == shown) return
        if (before == null || before.title != shown.title) {
            if (objective.displayName() != shown.title) objective.displayName(shown.title)
        }
        if (before == null || before.numberStyle != shown.numberStyle) {
            val format = shown.numberStyle?.let(NumberFormat::styled) ?: NumberFormat.blank()
            if (objective.numberFormat() != format) objective.numberFormat(format)
        }
        val kept = before?.takeIf { it.lines.size == shown.lines.size }
        for (index in 0 until Surface.Sidebar.MAX_LINES) {
            if (kept != null && kept.lines.getOrNull(index) == shown.lines.getOrNull(index) &&
                kept.numbers.getOrNull(index) == shown.numbers.getOrNull(index)
            ) {
                continue
            }
            val score = objective.getScore(ENTRIES[index])
            val line = shown.lines.getOrNull(index)
            if (line == null) {
                if (score.isScoreSet) score.resetScore()
                continue
            }
            if (!score.isScoreSet || score.score != shown.lines.size - index) score.score = shown.lines.size - index
            if (score.customName() != line) score.customName(line)
            val number = shown.numbers.getOrNull(index)?.let(NumberFormat::fixed)
            if (score.numberFormat() != number) score.numberFormat(number)
        }
    }

    /** Gives back the board the player had, if Sculk's is still the one they see. */
    override fun release() {
        latest = null
        val ours = board ?: return
        val back = previous ?: Bukkit.getScoreboardManager().mainScoreboard
        board = null
        objective = null
        names.drop(ours)
        if (player.isOnline && player.scoreboard === ours) player.scoreboard = back
    }

    private fun writes(action: () -> Unit) {
        if (REGIONIZED) tasks.onGlobal(action = action) else action()
    }

    private fun onPlayer(action: () -> Unit) {
        tasks.onEntity(player, action = action)
    }

    private companion object {
        const val OBJECTIVE = "sculk_hud"
        val ENTRIES = Array(Surface.Sidebar.MAX_LINES) { "sculk_line_$it" }
    }
}

/** Draws the scoreboard surfaces on [board] and the rest natively; the server's scoreboards are never touched. */
private class BoardSink(private val native: PaperSink, private val board: HudBoard) : HudSink by native {
    override fun sidebar(shown: Shown.Sidebar?): Boolean = if (shown == null) {
        board.hideSidebar()
        true
    } else {
        board.sidebar(
            shown.title,
            shown.lines.mapIndexed { index, line -> SidebarRow(line, shown.numbers.getOrNull(index)) },
            shown.numberStyle,
        )
    }

    override val perViewer: Boolean get() = true

    override fun nametag(shown: Shown.Nametag?, perViewer: PerViewer<NametagText>?): Boolean = if (shown == null) {
        board.hideNametag()
        true
    } else {
        board.nametag(NametagText(shown.prefix, shown.suffix), perViewer)
    }

    override fun belowName(shown: Shown.BelowName?, perViewer: PerViewer<Component>?): Boolean = if (shown == null) {
        board.hideBelowName()
        true
    } else {
        board.belowName(shown.text, perViewer)
    }

    override fun release() {
        board.close()
    }
}

/**
 * The nametags and below-name lines of every HUD of one `Huds`: one team and one score per player,
 * on the main board and copied onto each board Sculk gave a player for a sidebar, so the cost grows
 * with the player count, not its square. Text is the target's, the same for every viewer.
 */
internal class NameBoards(private val tasks: OwnerTasks) {
    // Touched only inside writes: the main thread on Paper, the global tick on Canvas.
    private val nametags = HashMap<String, Shown.Nametag>()
    private val belowNames = HashMap<String, Component>()
    private val boards: MutableSet<Scoreboard> = Collections.newSetFromMap(IdentityHashMap())

    /** Shows or removes [entry]'s nametag; false while another plugin has them in a team on the main board. */
    fun nametag(entry: String, shown: Shown.Nametag?): Boolean {
        if (shown != null && foreignTeam(entry)) return false
        writes {
            when {
                shown == null -> if (nametags.remove(entry) != null) everyBoard { it.getTeam(TEAM + entry)?.unregister() }

                // Re-checked here: another plugin may have taken the player between the check and this write.
                foreignTeam(entry) -> {}

                else -> {
                    nametags[entry] = shown
                    everyBoard { writeTeam(it, entry, shown) }
                }
            }
        }
        return true
    }

    /** Shows or removes [entry]'s below-name line; false while another plugin's objective holds that slot. */
    fun belowName(entry: String, text: Component?): Boolean {
        if (text != null && foreignBelowName()) return false
        writes {
            when {
                text == null -> if (belowNames.remove(entry) != null) everyBoard { removeScore(it, entry) }

                foreignBelowName() -> {}

                else -> {
                    belowNames[entry] = text
                    everyBoard { writeScore(it, entry, text) }
                }
            }
        }
        return true
    }

    fun forget(entry: String) {
        nametag(entry, null)
        belowName(entry, null)
    }

    /**
     * Removes from the main board the teams and below-name scores a previous run left for players who
     * are not online, which the server saved with the board. A live HUD's player is always online, so
     * another `Huds` loses nothing.
     */
    fun sweep() {
        tasks.onGlobal {
            val main = Bukkit.getScoreboardManager().mainScoreboard
            for (team in main.teams.toList()) {
                if (team.name.startsWith(TEAM) && Bukkit.getPlayerExact(team.name.removePrefix(TEAM)) == null) team.unregister()
            }
            val objective = main.getObjective(OBJECTIVE) ?: return@onGlobal
            for (entry in main.entries.toList()) {
                val score = objective.getScore(entry)
                if (score.isScoreSet && Bukkit.getPlayerExact(entry) == null) score.resetScore()
            }
            if (main.entries.none { objective.getScore(it).isScoreSet }) objective.unregister()
        }
    }

    /** Copies everything onto [board], a board Sculk just made; called inside writes. */
    fun adopt(board: Scoreboard) {
        boards += board
        nametags.forEach { (entry, shown) -> writeTeam(board, entry, shown) }
        belowNames.forEach { (entry, text) -> writeScore(board, entry, text) }
    }

    fun drop(board: Scoreboard) {
        writes { boards -= board }
    }

    private fun everyBoard(action: (Scoreboard) -> Unit) {
        action(Bukkit.getScoreboardManager().mainScoreboard)
        boards.forEach(action)
    }

    private fun foreignTeam(entry: String): Boolean =
        Bukkit.getScoreboardManager().mainScoreboard.getEntryTeam(entry)?.let { it.name != TEAM + entry } ?: false

    private fun foreignBelowName(): Boolean =
        Bukkit.getScoreboardManager().mainScoreboard.getObjective(DisplaySlot.BELOW_NAME)?.let { it.name != OBJECTIVE } ?: false

    private fun writeTeam(board: Scoreboard, entry: String, shown: Shown.Nametag) {
        val team = board.getTeam(TEAM + entry) ?: board.registerNewTeam(TEAM + entry)
        if (team.prefix() != shown.prefix) team.prefix(shown.prefix)
        if (team.suffix() != shown.suffix) team.suffix(shown.suffix)
        if (!team.hasEntry(entry)) team.addEntry(entry)
    }

    // The client draws a below-name score as its number format followed by the objective's name, so
    // a fixed format per player and an empty name show exactly the rendered text.
    private fun writeScore(board: Scoreboard, entry: String, text: Component) {
        val objective = board.getObjective(OBJECTIVE)
            ?: board.registerNewObjective(OBJECTIVE, Criteria.DUMMY, Component.empty()).also { it.setDisplaySlot(DisplaySlot.BELOW_NAME) }
        val score = objective.getScore(entry)
        val format = NumberFormat.fixed(text)
        if (!score.isScoreSet) score.score = 0
        if (score.numberFormat() != format) score.numberFormat(format)
    }

    private fun removeScore(board: Scoreboard, entry: String) {
        val objective = board.getObjective(OBJECTIVE) ?: return
        if (belowNames.isEmpty()) objective.unregister() else objective.getScore(entry).resetScore()
    }

    private fun writes(action: () -> Unit) {
        if (REGIONIZED) tasks.onGlobal(action = action) else action()
    }

    private companion object {
        const val TEAM = "sculk_name_"
        const val OBJECTIVE = "sculk_below"
    }
}
