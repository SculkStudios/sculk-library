@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.presentation

import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import net.kyori.adventure.title.Title
import org.bukkit.NamespacedKey
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import studio.sculk.event.EventPriority
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PaperProbes
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.PlayerArrivals
import studio.sculk.paper.requireSameOption
import studio.sculk.paper.service
import studio.sculk.placeholder.PlaceholderChange
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.text.Text
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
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
        val lanes = actionBarLanes(runtime)
        Huds(
            runtime.plugin,
            runtime.ownerTasks,
            runtime.arrivals,
            runtime.scope.resources,
            placeholders,
            text ?: Text.DEFAULT,
            boards,
            lanes,
        )
    }
    requireSameOption("Huds", "placeholders", placeholders, huds.placeholders)
    requireSameOption("Huds", "text", text, huds.text)
    requireSameOption("Huds", "boards", boards, huds.boards)
    return huds
}

/**
 * Shows [HudLayout]s, one per player, and redraws each surface only when a placeholder it used
 * changed, its interval came round or its condition flipped. Every HUD ends when its
 * player leaves or the runtime closes.
 *
 * Thread-safe. A HUD runs on its player's thread: the main thread on Paper, the player's region on
 * Folia and Canvas.
 */
@SculkStable
public class Huds internal constructor(
    private val plugin: Plugin,
    internal val tasks: OwnerTasks,
    arrivals: PlayerArrivals,
    scope: ResourceScope,
    internal val placeholders: PlaceholderRegistry?,
    internal val text: Text,
    internal val boards: HudBoards? = null,
    internal val lanes: ActionBarLanes? = null,
    internal val names: NameBoards = NameBoards(tasks),
) {
    private val huds = ConcurrentHashMap<UUID, PlayerHud>()
    private val listener = JoinAndQuit()

    // The layout every joining player is shown; a new default replaces it, and only its own handle clears it.
    private val joining = AtomicReference<HudLayout?>()

    // The rules choosing each player's layout, replacing the joining default while set.
    internal class RuleRegistration(val rules: HudRules)

    private val ruling = AtomicReference<RuleRegistration?>()

    // Players who turned their HUD off: read from their data on join, written there on the player's thread.
    private val hidden = ConcurrentHashMap.newKeySet<UUID>()
    private val hiddenKey = NamespacedKey(plugin, "hud_hidden")

    // Read on every player's thread at each wake; written rarely, as modules add and remove their lines.
    private val sections = CopyOnWriteArrayList<SidebarSection>()

    @Volatile private var closed = false

    init {
        plugin.server.pluginManager.registerEvents(listener, plugin)
        arrivals.follow(scope, EventPriority.NORMAL) { player, _ -> apply(player) }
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
     * on Folia only with boards that do not need the server's scoreboards.
     */
    public val sidebarAvailable: Boolean get() = SCOREBOARDS || boards != null

    /**
     * Shows [layout] to [player], replacing any HUD of this `Huds` they had, from any thread. A
     * layout with a sidebar, nametag or below-name line on a server without scoreboards, and with
     * no other boards, returns [SculkFailure.UnsupportedCapability] and shows nothing.
     */
    public fun show(player: Player, layout: HudLayout): SculkResult<PlayerHud> {
        unsupported(layout)?.let { return it }
        return SculkResult.success(install(player, layout, null))
    }

    private fun install(player: Player, layout: HudLayout, owner: RuleRegistration?): PlayerHud {
        val hud = PlayerHud(this, plugin, player, layout, text, placeholders, owner)
        huds.put(player.uniqueId, hud)?.close()
        hud.start()
        return hud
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
     * showed. Replacing rules removes their HUD for players the new rules do not match, leaving independently
     * shown HUDs alone. Fails as [show] does for any rule's layout, showing nothing.
     */
    @SculkExperimental
    public fun rules(rules: HudRules, recheckTicks: Int = DEFAULT_RECHECK_TICKS): SculkResult<SculkHandle> {
        require(recheckTicks >= 1) { "rules are checked every tick at most, not every $recheckTicks" }
        rules.rules.firstNotNullOfOrNull { unsupported(it.layout) }?.let { return it }
        val registration = RuleRegistration(rules)
        ruling.set(registration)
        plugin.server.onlinePlayers.forEach { player -> tasks.onEntity(player) { apply(player) } }
        recheck(registration, recheckTicks)
        return SculkResult.success(
            SculkHandle.once {
                if (ruling.compareAndSet(registration, null)) {
                    // A replacement may close before its first check has taken over the preceding HUDs.
                    plugin.server.onlinePlayers.forEach { player -> tasks.onEntity(player) { apply(player) } }
                }
            },
        )
    }

    private fun recheck(rules: RuleRegistration, every: Int) {
        tasks.onGlobal(delayTicks = every) {
            if (closed || ruling.get() !== rules) return@onGlobal
            plugin.server.onlinePlayers.forEach { player -> tasks.onEntity(player) { apply(player) } }
            recheck(rules, every)
        }
    }

    // Player thread only: shows the layout the rules choose, leaving a HUD that is already it untouched.
    private fun apply(player: Player) {
        if (closed || !player.isOnline) return
        val registration = ruling.get()
        val current = huds[player.uniqueId]
        val chosen = if (player.uniqueId in hidden) null else registration?.rules?.layoutFor(player)
        if (ruling.get() !== registration) return
        when {
            chosen == null -> if (current?.ruleOwner != null) current.close()
            current == null || current.layout !== chosen -> install(player, chosen, registration)
            current.ruleOwner != null && current.ruleOwner !== registration -> current.ruleOwner = registration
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
     * parsed as markup and winning over a registered one of the same name:
     * `huds.title(player, "<primary>Welcome", "<muted><address>", mapOf("address" to address))`.
     */
    @SculkExperimental
    public fun title(player: Player, title: String, subtitle: String, values: Map<String, Any?>, times: Title.Times = Title.DEFAULT_TIMES) {
        showTitle(player, title, subtitle, text.placeholders(values), times)
    }

    private fun showTitle(player: Player, title: String, subtitle: String, values: TagResolver, times: Title.Times) {
        val show = {
            val resolver = placeholders.beneath(values, player)
            player.showTitle(Title.title(text.render(title, resolver), text.render(subtitle, resolver), times))
        }
        tasks.onEntity(player, action = show)
    }

    /** Clears [player]'s title, from any thread. */
    public fun clearTitle(player: Player) {
        tasks.onEntity(player) { player.clearTitle() }
    }

    /** The HUD [player] has from this `Huds`; null when it showed them none or closed it. */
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
        fun onQuit(event: PlayerQuitEvent) {
            hidden -= event.player.uniqueId
            huds[event.player.uniqueId]?.left()
        }
    }
}

private const val DEFAULT_RECHECK_TICKS = 100

// Decided by class, because probing with a write would itself be refused off the main thread on Paper.
// Folia and Canvas are regionized; Folia throws on every scoreboard write, and Canvas restores them but
// checks that each runs on the global tick.
internal val REGIONIZED: Boolean by lazy { PaperProbes.classExists("io.papermc.paper.threadedregions.RegionizedServer") }
internal val SCOREBOARDS: Boolean by lazy { !REGIONIZED || PaperProbes.classExists("io.canvasmc.canvas.region.RegionTickData") }

/** This registry's placeholders for [player] with a message's own [values] over them: the last resolver that has a tag answers it. */
internal fun PlaceholderRegistry?.beneath(values: TagResolver, player: Player): TagResolver =
    if (this == null) values else TagResolver.resolver(resolver(player), values)
