@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.presentation

import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.annotation.SculkStable
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.text.RecordingResolver
import studio.sculk.text.Text
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** One player's HUD. [refresh] redraws everything; [close] removes it. */
@SculkStable
public class PlayerHud internal constructor(
    private val huds: Huds,
    private val plugin: Plugin,
    public val player: Player,
    internal val layout: HudLayout,
    private val text: Text,
    private val placeholders: PlaceholderRegistry?,
    internal var ruleOwner: Huds.RuleRegistration?,
) {
    private val sink: HudSink = PaperSink(huds.tasks, player, huds.names, huds.lanes).let { native ->
        huds.boards?.let { boards ->
            BoardSink(native, if (boards is ViewerBoards) boards.open(player, ::appeared) else boards.attach(player, ::refresh))
        } ?: native
    }
    private val renderer = HudRenderer(layout, text, ::now, ::watch)
    private val engine = HudEngine(layout, player, ::render, sink, ::renderFor, ::failed) { huds.liveSections }
    private val start = TimeSource.Monotonic.markNow()
    private var pending: Long? = null

    // The first render for one viewer that failed in this task; player thread only.
    private var failure: Exception? = null

    // Tags changed and viewers who appeared since the last hop to the player's thread, and whether that hop is scheduled.
    private val signalled = ConcurrentHashMap.newKeySet<String>()
    private val newcomers = ConcurrentHashMap.newKeySet<BoardViewer>()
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
        hop()
    }

    // A board found that viewer needs their own text of this player's name.
    private fun appeared(viewer: BoardViewer) {
        if (!isOpen) return
        newcomers += viewer
        hop()
    }

    private fun hop() {
        // One hop per tick however many tags change or viewers appear, from whichever thread; it draws them at once.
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
        // Before the marked surfaces draw: the engine leaves a name that is about to draw for everyone to that draw.
        if (newcomers.isNotEmpty() && engine.appeared(newcomers.filter(newcomers::remove))) marked = true
        if (marked) run(now())
        raise()
    }

    private fun failed(render: Exception) {
        if (failure == null) failure = render
    }

    /** Ends a task once all its work is done: what failed goes to the owner's task, which logs it. */
    private fun raise() {
        val first = failure ?: return
        failure = null
        throw first
    }

    // The player has gone: nothing can be sent and the server drops their bars, but their board stays
    // registered for nametag copies and their name's teams and scores live on shared boards.
    internal fun left() {
        isOpen = false
        huds.ended(this)
        huds.names.forget(player.name)
        sink.release()
    }

    private fun render(template: String): Rendered = renderer.render(template, placeholders?.resolver(player) ?: TagResolver.empty())

    // The resolver for the pair adds relational placeholders, such as an ally or enemy colour.
    private fun renderFor(viewer: UUID, template: String): Rendered? {
        val registry = placeholders ?: return null
        val other = plugin.server.getPlayer(viewer) ?: return null
        return renderer.render(template, registry.resolver(other, player))
    }

    private fun watch(tag: String) {
        if (tag !in watched) watched = watched + tag
    }

    /** At most one wake pending; an earlier request schedules an earlier one. Player thread only. */
    private fun wakeAt(tick: Long) {
        if (!isOpen) return
        pending?.let { if (it <= tick) return }
        pending = tick
        val delay = (tick - now()).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        // Refused only while the plugin disables, when its scope closes every HUD.
        huds.tasks.onEntity(player, delayTicks = delay, refused = { pending = null }) { run(tick) }
    }

    private fun run(tick: Long) {
        if (pending == tick) pending = null
        if (!isOpen) return
        engine.wake(now())?.let(::wakeAt)
        raise()
    }

    // Game ticks since this HUD began, at the nominal rate: frames advance on schedule even when the server lags.
    private fun now(): Long = start.elapsedNow().inWholeMilliseconds / TICK.inWholeMilliseconds

    private fun onPlayer(action: () -> Unit) {
        huds.tasks.onEntity(player, action = action)
    }

    private companion object {
        val TICK: Duration = 50.milliseconds
    }
}

/** Frames inherit the same placeholder binding and dependency tracking as the outer template. */
internal class HudRenderer(
    private val layout: HudLayout,
    private val text: Text,
    private val tick: () -> Long,
    private val watch: (String) -> Unit = {},
) {
    fun render(template: String, values: TagResolver): Rendered {
        val used = HashSet<String>()
        lateinit var resolver: TagResolver
        val animated = AnimationResolver(layout.animations, text, tick) { resolver }
        resolver = RecordingResolver(TagResolver.resolver(animated, values), used, watch)
        return Rendered(text.render(template, resolver), used)
    }
}
