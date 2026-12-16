@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.presentation

import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerQuitEvent
import studio.sculk.ResourceScope
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.event.EventPriority
import studio.sculk.event.SculkEvents
import studio.sculk.event.listen
import studio.sculk.execution.SculkScope
import studio.sculk.execution.toTicks
import studio.sculk.paper.OwnerTasks
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.PlayerArrivals
import studio.sculk.paper.requireSameOption
import studio.sculk.paper.service
import studio.sculk.text.Text
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration

/**
 * The [BossBars] of [runtime]'s plugin: made on the first call, the same instance on every later one,
 * and closed with the runtime, which takes every bar down. Titles render with [text], `Text.DEFAULT`
 * unless the first call gave one; a later call naming a different one throws [IllegalStateException].
 */
@SculkExperimental
public fun BossBars(runtime: PaperRuntime, text: Text? = null): BossBars {
    val bars = runtime.service(PaperBossBars::class) {
        PaperBossBars(runtime.events, runtime.arrivals, runtime.ownerTasks, text ?: Text.DEFAULT, runtime.scope) {
            runtime.plugin.server.onlinePlayers
        }
    }
    requireSameOption("BossBars", "text", text, bars.text)
    return bars
}

/**
 * Boss bars that many players share: one event bar for the whole server, one per arena. A bar is one
 * object whatever its number of viewers, so changing its title or progress sends one update to each
 * of them; a bar whose text differs per player belongs in a [HudLayout] instead.
 *
 * Thread-safe. Changes may come from any thread; each player is shown or hidden on their own thread,
 * and every change to a bar is serialised, as the server's own bar is not thread-safe on Folia.
 * `FakeBossBars` in the `testing` package records the same without a server.
 */
@SculkExperimental
public interface BossBars {
    /**
     * Shows a bar titled [template], with [values] as placeholders never parsed as markup, to [viewers],
     * kept in step as players join, change world and leave. It lasts until it is closed or [scope]
     * closes, the plugin's when null. [progress] is clamped to 0 to 1.
     */
    public fun show(
        template: String,
        viewers: BarViewers = BarViewers.Everyone,
        progress: Float = 1f,
        color: BossBar.Color = BossBar.Color.WHITE,
        overlay: BossBar.Overlay = BossBar.Overlay.PROGRESS,
        values: Map<String, Any?> = emptyMap(),
        scope: SculkScope? = null,
    ): SharedBossBar

    /**
     * As [show], and closes the bar once [duration] passes, as [SharedBossBar.expireAfter] does: for a bar that
     * stays up while something keeps happening, such as votes coming in, call [SharedBossBar.expireAfter] again
     * on each update to restart the time.
     */
    @SculkExperimental
    public fun show(
        template: String,
        duration: Duration,
        viewers: BarViewers = BarViewers.Everyone,
        progress: Float = 1f,
        color: BossBar.Color = BossBar.Color.WHITE,
        overlay: BossBar.Overlay = BossBar.Overlay.PROGRESS,
        values: Map<String, Any?> = emptyMap(),
        scope: SculkScope? = null,
    ): SharedBossBar = show(template, viewers, progress, color, overlay, values, scope).also { it.expireAfter(duration) }
}

/** Who sees a [SharedBossBar] besides the players [SharedBossBar.add] adds. */
@SculkExperimental
public sealed interface BarViewers {
    /** Every online player, and each one who joins. */
    @SculkExperimental
    public data object Everyone : BarViewers

    /** Only the players [SharedBossBar.add] adds; a player who leaves is not shown it again on rejoining. */
    @SculkExperimental
    public data object Chosen : BarViewers

    /**
     * The players [test] accepts: asked of everyone online when the bar opens, of each player when they
     * join or change world, and of everyone again on [SharedBossBar.refresh]. Runs on the player's thread.
     */
    @SculkExperimental
    public class Matching(public val test: (Player) -> Boolean) : BarViewers
}

/** One boss bar shown to many players. Closing it takes it down for everyone. */
@SculkExperimental
public interface SharedBossBar : SculkHandle {
    /** Who it is shown to now, or is about to be once their thread runs. */
    public val viewers: Set<UUID>

    /** False once it was closed or its scope closed. */
    public val isOpen: Boolean

    /** Who sees it besides the players added and removed by hand. */
    public val audience: BarViewers

    /** The title as rendered now. */
    public val title: Component

    /** How full it is now, 0 to 1. */
    public val progress: Float

    /** Its colour now. */
    public val color: BossBar.Color

    /** How it is divided now. */
    public val overlay: BossBar.Overlay

    /** Renders [template] with [values] as the new title for every viewer. */
    public fun title(template: String, values: Map<String, Any?> = emptyMap())

    /** Sets how full it is, clamped to 0 to 1. */
    public fun progress(progress: Float)

    /** Sets its colour. */
    public fun color(color: BossBar.Color)

    /** Sets how it is divided into notches. */
    public fun overlay(overlay: BossBar.Overlay)

    /** Shows it to [player] until they leave, [remove] or it closes. */
    public fun add(player: Player)

    /** Hides it from [player]; one [BarViewers.Everyone] or [BarViewers.Matching] accepts sees it again after rejoining. */
    public fun remove(player: Player)

    /** Asks [BarViewers.Matching] again of every online player, showing or hiding it as the answer changed. */
    public fun refresh()

    /**
     * Closes it once [duration] passes, measured in server ticks, unless this is called again first: each call
     * restarts the time, so a bar refreshed on every update closes [duration] after the last one. A duration under a
     * tick closes it on the next tick. Does nothing once it is closed. Any thread.
     */
    @SculkExperimental
    public fun expireAfter(duration: Duration)
}

internal class PaperBossBars(
    events: SculkEvents,
    arrivals: PlayerArrivals,
    private val tasks: OwnerTasks,
    internal val text: Text,
    private val owner: SculkScope,
    private val online: () -> Collection<Player>,
) : BossBars {
    private val open = CopyOnWriteArrayList<PaperSharedBossBar>()

    init {
        events.listen<PlayerJoinEvent>(EventPriority.MONITOR) { event -> open.forEach { it.joined(event.player) } }
        arrivals.follow(owner.resources) { player, _ -> open.forEach { it.joined(player) } }
        events.listen<PlayerQuitEvent>(EventPriority.MONITOR) { event -> open.forEach { it.left(event.player) } }
    }

    override fun show(
        template: String,
        viewers: BarViewers,
        progress: Float,
        color: BossBar.Color,
        overlay: BossBar.Overlay,
        values: Map<String, Any?>,
        scope: SculkScope?,
    ): SharedBossBar {
        val title = text.render(template, text.placeholders(values))
        val bar = BossBar.bossBar(title, progress.coerceIn(0f, 1f), color, overlay)
        val shared = PaperSharedBossBar(bar, viewers, text, tasks, (scope ?: owner).resources, online) { open.remove(it) }
        open += shared
        (scope ?: owner).resources.own(shared)
        if (shared.isOpen) shared.refresh()
        return shared
    }
}

/**
 * One Adventure bar and the players it is shown to. Paper's bar behind it keeps its viewers in a plain
 * set and broadcasts every change to them, so every show, hide and change holds [lock]: on Folia they
 * come from several region threads at once.
 */
internal class PaperSharedBossBar(
    private val bar: BossBar,
    override val audience: BarViewers,
    private val text: Text,
    private val tasks: OwnerTasks,
    private val scope: ResourceScope,
    private val online: () -> Collection<Player>,
    private val closed: (PaperSharedBossBar) -> Unit,
) : SharedBossBar {
    private val lock = Any()
    private val shown = ConcurrentHashMap<UUID, Player>()

    // Added by hand: kept by Chosen, and by the others until the player leaves.
    private val chosen = ConcurrentHashMap.newKeySet<UUID>()

    // Each expireAfter takes the next number; a timer closes the bar only while its number is still the latest.
    private val expiry = AtomicLong()

    @Volatile override var isOpen: Boolean = true
        private set

    override val viewers: Set<UUID> get() = shown.keys.toSet()

    override val title: Component get() = synchronized(lock) { bar.name() }

    override val progress: Float get() = synchronized(lock) { bar.progress() }

    override val color: BossBar.Color get() = synchronized(lock) { bar.color() }

    override val overlay: BossBar.Overlay get() = synchronized(lock) { bar.overlay() }

    override fun title(template: String, values: Map<String, Any?>) {
        val rendered = text.render(template, text.placeholders(values))
        synchronized(lock) { bar.name(rendered) }
    }

    override fun progress(progress: Float) {
        synchronized(lock) { bar.progress(progress.coerceIn(0f, 1f)) }
    }

    override fun color(color: BossBar.Color) {
        synchronized(lock) { bar.color(color) }
    }

    override fun overlay(overlay: BossBar.Overlay) {
        synchronized(lock) { bar.overlay(overlay) }
    }

    override fun add(player: Player) {
        chosen += player.uniqueId
        tasks.onEntity(player) { showTo(player) }
    }

    override fun remove(player: Player) {
        chosen -= player.uniqueId
        tasks.onEntity(player, refused = { hideFrom(player) }) { hideFrom(player) }
    }

    override fun refresh() {
        if (audience == BarViewers.Chosen) return
        online().forEach { player -> tasks.onEntity(player) { decide(player) } }
    }

    override fun expireAfter(duration: Duration) {
        if (!isOpen) return
        val mine = expiry.incrementAndGet()
        tasks.onGlobal(delayTicks = duration.toTicks().coerceAtLeast(1), refused = ::close) { if (expiry.get() == mine) close() }
    }

    // Player thread: join and world change.
    internal fun joined(player: Player) {
        if (isOpen) decide(player)
    }

    // Player thread: hidden as they leave, so the server's bar holds no reference to a player who is gone.
    internal fun left(player: Player) {
        chosen -= player.uniqueId
        synchronized(lock) { if (shown.remove(player.uniqueId) != null) player.hideBossBar(bar) }
    }

    private fun decide(player: Player) {
        val wanted = player.uniqueId in chosen || when (audience) {
            BarViewers.Everyone -> true
            BarViewers.Chosen -> false
            is BarViewers.Matching -> audience.test(player)
        }
        if (wanted) showTo(player) else hideFrom(player)
    }

    private fun showTo(player: Player) {
        synchronized(lock) {
            if (isOpen && shown.putIfAbsent(player.uniqueId, player) == null) player.showBossBar(bar)
        }
    }

    private fun hideFrom(player: Player) {
        synchronized(lock) { if (shown.remove(player.uniqueId) != null) player.hideBossBar(bar) }
    }

    override fun close() {
        val viewers = synchronized(lock) {
            if (!isOpen) return
            isOpen = false
            shown.values.toList()
        }
        closed(this)
        scope.release(this)
        // Refused only while the plugin disables outside a shutdown: then it is hidden from here.
        viewers.forEach { player -> tasks.onEntity(player, refused = { hideFrom(player) }) { hideFrom(player) } }
    }

    override fun toString(): String = "SharedBossBar(${shown.size} viewers, $audience)"
}
