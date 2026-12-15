@file:OptIn(SculkExperimental::class)

package studio.sculk.presentation.testing

import net.kyori.adventure.bossbar.BossBar
import net.kyori.adventure.text.Component
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import studio.sculk.execution.toTicks
import studio.sculk.presentation.BarViewers
import studio.sculk.presentation.BossBars
import studio.sculk.presentation.SharedBossBar
import studio.sculk.text.Text
import java.util.UUID
import kotlin.time.Duration

/**
 * A [BossBars] for tests without a server. Players are online once [join] says so; [join], [changeWorld]
 * and [quit] keep every bar's viewers in step as the server's events would, and [BarViewers.Matching]
 * is asked of the player there. Titles render with [text]; nothing is drawn. It keeps its own clock in ticks, which
 * [advance] moves to close bars whose [SharedBossBar.expireAfter] ran out. Thread-safe.
 *
 * ```kotlin
 * val bars = FakeBossBars()
 * bars.join(steve)
 * val event = bars.show("<primary>Double votes")
 * assertEquals(setOf(steve.uniqueId), event.viewers)
 * ```
 */
@SculkExperimental
public class FakeBossBars(private val text: Text = Text.DEFAULT) : BossBars {
    private val lock = Any()
    private val online = LinkedHashMap<UUID, Player>()
    private val all = ArrayList<FakeSharedBossBar>()

    /** Every bar shown here, closed or not, in order. */
    public val bars: List<FakeSharedBossBar> get() = synchronized(lock) { all.toList() }

    /** The players online here. */
    public val players: List<Player> get() = synchronized(lock) { online.values.toList() }

    private var now = 0L

    /** The ticks the clock has advanced. */
    public val ticks: Long get() = synchronized(lock) { now }

    /** Moves the clock on by [ticks], closing every bar whose time ran out on the way. */
    public fun advance(ticks: Int) {
        require(ticks >= 0) { "the clock only moves forward" }
        val at = synchronized(lock) {
            now += ticks
            now
        }
        bars.forEach { it.expireBy(at) }
    }

    /** [player] joins: every open bar that wants them shows to them. */
    public fun join(player: Player) {
        synchronized(lock) { online[player.uniqueId] = player }
        bars.forEach { it.decide(player) }
    }

    /** [player] changes world, which asks [BarViewers.Matching] again. */
    public fun changeWorld(player: Player) {
        bars.forEach { it.decide(player) }
    }

    /** [player] leaves: no bar shows to them any more. */
    public fun quit(player: Player) {
        synchronized(lock) { online.remove(player.uniqueId) }
        bars.forEach { it.left(player) }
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
        val bar = FakeSharedBossBar(this, text, viewers, text.render(template, text.placeholders(values)), progress, color, overlay)
        synchronized(lock) { all += bar }
        scope?.resources?.own(bar)
        bar.refresh()
        return bar
    }
}

/** A bar of [FakeBossBars]: what it shows and to whom, as the real one would. */
@SculkExperimental
public class FakeSharedBossBar internal constructor(
    private val owner: FakeBossBars,
    private val text: Text,
    override val audience: BarViewers,
    title: Component,
    progress: Float,
    color: BossBar.Color,
    overlay: BossBar.Overlay,
) : SharedBossBar {
    private val shown = LinkedHashSet<UUID>()
    private val chosen = HashSet<UUID>()

    @Volatile override var title: Component = title
        private set

    @Volatile override var progress: Float = progress.coerceIn(0f, 1f)
        private set

    @Volatile override var color: BossBar.Color = color
        private set

    @Volatile override var overlay: BossBar.Overlay = overlay
        private set

    @Volatile override var isOpen: Boolean = true
        private set

    override val viewers: Set<UUID> get() = synchronized(this) { shown.toSet() }

    // The tick of [FakeBossBars.ticks] at which [expireAfter] closes it; null while it has no expiry.
    private var closesAt: Long? = null

    override fun expireAfter(duration: Duration) {
        val at = owner.ticks + duration.toTicks().coerceAtLeast(1)
        synchronized(this) { if (isOpen) closesAt = at }
    }

    internal fun expireBy(tick: Long) {
        val due = synchronized(this) { closesAt?.let { it <= tick } == true }
        if (due) close()
    }

    override fun title(template: String, values: Map<String, Any?>) {
        title = text.render(template, text.placeholders(values))
    }

    override fun progress(progress: Float) {
        this.progress = progress.coerceIn(0f, 1f)
    }

    override fun color(color: BossBar.Color) {
        this.color = color
    }

    override fun overlay(overlay: BossBar.Overlay) {
        this.overlay = overlay
    }

    override fun add(player: Player) {
        synchronized(this) {
            chosen += player.uniqueId
            if (isOpen) shown += player.uniqueId
        }
    }

    override fun remove(player: Player) {
        synchronized(this) {
            chosen -= player.uniqueId
            shown -= player.uniqueId
        }
    }

    override fun refresh() {
        if (audience != BarViewers.Chosen) owner.players.forEach(::decide)
    }

    internal fun decide(player: Player) {
        val wanted = synchronized(this) { player.uniqueId in chosen } || when (audience) {
            BarViewers.Everyone -> true
            BarViewers.Chosen -> false
            is BarViewers.Matching -> audience.test(player)
        }
        synchronized(this) {
            if (wanted && isOpen) shown += player.uniqueId else shown -= player.uniqueId
        }
    }

    internal fun left(player: Player) {
        synchronized(this) {
            chosen -= player.uniqueId
            shown -= player.uniqueId
        }
    }

    override fun close() {
        synchronized(this) {
            isOpen = false
            shown.clear()
        }
    }

    override fun toString(): String = "FakeSharedBossBar(${viewers.size} viewers, $audience)"
}
