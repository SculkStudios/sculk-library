@file:OptIn(SculkExperimental::class, SculkInternal::class)

package studio.sculk.presentation

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerQuitEvent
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
import studio.sculk.paper.requireSameOption
import studio.sculk.paper.service
import studio.sculk.placeholder.PlaceholderRegistry
import studio.sculk.text.Text
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The [ActionBars] of [runtime]'s plugin: made on the first call, the same instance on every later
 * one, and closed with the runtime. Templates render with [placeholders] and [text], `Text.DEFAULT`
 * unless the first call gave one; a later call naming a different one throws [IllegalStateException].
 */
@SculkExperimental
public fun ActionBars(runtime: PaperRuntime, placeholders: PlaceholderRegistry? = null, text: Text? = null): ActionBars {
    val bars = runtime.service(PaperActionBars::class) {
        PaperActionBars(runtime, actionBarLanes(runtime), placeholders, text ?: Text.DEFAULT)
    }
    requireSameOption("ActionBars", "placeholders", placeholders, bars.placeholders)
    requireSameOption("ActionBars", "text", text, bars.text)
    return bars
}

/**
 * Short messages in the action bar, such as "+1 vote" or "You are in combat", that share it with the
 * plugin's HUDs and warmups instead of fighting them. While a message shows, the action bar of a
 * [HudLayout] waits beneath it and comes back when it ends, without a tick of the HUD drawing over it.
 * Of several messages the one with the highest priority shows, the newest of equal ones. Warmups and
 * countdowns of `Countdowns` hold the bar at priority 0 while they run.
 *
 * Thread-safe; every message draws on its player's thread. `FakeActionBars` in the `testing` package
 * keeps the same order without a server.
 */
@SculkExperimental
public interface ActionBars {
    /**
     * Shows [template] in [player]'s action bar for [duration], from any thread, with [values] as
     * placeholders never parsed as markup. It is drawn again as needed so the client does not fade it
     * early, and ends when [duration] runs out, the handle closes, the player leaves or [scope] closes,
     * the plugin's when null. A duration under a tick shows it for one tick.
     */
    public fun show(
        player: Player,
        template: String,
        duration: Duration = DEFAULT_DURATION,
        priority: Int = 0,
        values: Map<String, Any?> = emptyMap(),
        scope: SculkScope? = null,
    ): SculkHandle

    /**
     * Shows [template] in [player]'s action bar for the whole of [duration] once its turn comes: after every message
     * queued for [player] before it, and while no message of [priority] or above shows. Messages that features queue
     * this way follow one another instead of hiding each other; one [show] puts above a queued message still covers
     * it. Closing the handle, the player leaving or [scope] closing, the plugin's when null, takes it out of the queue
     * or down. From any thread, with [values] as placeholders never parsed as markup.
     */
    @SculkExperimental
    public fun queue(
        player: Player,
        template: String,
        duration: Duration = DEFAULT_DURATION,
        priority: Int = 0,
        values: Map<String, Any?> = emptyMap(),
        scope: SculkScope? = null,
    ): SculkHandle

    @SculkExperimental
    public companion object {
        /** How long [show] shows a message unless told otherwise: about as long as the client keeps one. */
        public val DEFAULT_DURATION: Duration = 3.seconds
    }
}

internal class PaperActionBars(
    private val runtime: PaperRuntime,
    private val lanes: ActionBarLanes,
    internal val placeholders: PlaceholderRegistry?,
    internal val text: Text,
) : ActionBars {
    private val tasks: OwnerTasks get() = runtime.ownerTasks

    override fun show(
        player: Player,
        template: String,
        duration: Duration,
        priority: Int,
        values: Map<String, Any?>,
        scope: SculkScope?,
    ): SculkHandle {
        val ticks = duration.toTicks().coerceAtLeast(1)
        val hold = ActionBarLane.Hold(priority, Component.empty())
        val release = { lanes.release(player, hold, redraw = true) }
        // Owned by the scope until it ends, so a closing scope takes the message down with it.
        val handle = (scope ?: runtime.scope).resources.ownedHandle { tasks.onEntity(player, refused = release, action = release) }
        tasks.onEntity(player) {
            if (hold.released) return@onEntity
            val resolver = TagResolver.resolver(text.placeholders(values), placeholders?.resolver(player) ?: TagResolver.empty())
            hold.text = text.render(template, resolver)
            lanes.hold(player, hold)
        }
        // Settled also when the player left first, so the scope lets go of the message either way.
        tasks.onEntity(player, delayTicks = ticks, settled = handle::close) {}
        return handle
    }

    override fun queue(
        player: Player,
        template: String,
        duration: Duration,
        priority: Int,
        values: Map<String, Any?>,
        scope: SculkScope?,
    ): SculkHandle {
        val ticks = duration.toTicks().coerceAtLeast(1)
        val hold = ActionBarLane.Hold(priority, Component.empty())
        val release = { lanes.release(player, hold, redraw = true) }
        val handle = (scope ?: runtime.scope).resources.ownedHandle { tasks.onEntity(player, refused = release, action = release) }
        tasks.onEntity(player, refused = handle::close) {
            if (hold.released) return@onEntity
            val resolver = TagResolver.resolver(text.placeholders(values), placeholders?.resolver(player) ?: TagResolver.empty())
            hold.text = text.render(template, resolver)
            // Its time starts when it does; the timer lets the scope go of it once it has shown.
            lanes.queue(player, hold, dropped = handle::close) { tasks.onEntity(player, delayTicks = ticks, settled = handle::close) {} }
        }
        return handle
    }
}

/** The lanes of [runtime]: one per runtime, shared by its HUDs, messages and warmups. */
internal fun actionBarLanes(runtime: PaperRuntime): ActionBarLanes =
    runtime.service(ActionBarLanes::class) { ActionBarLanes(runtime.events, runtime.ownerTasks) }

/**
 * Every player's [ActionBarLane] in one plugin, kept from their first action bar until they leave.
 * Thread-safe; each lane serialises its own calls, and the player's thread is where callers draw.
 */
internal class ActionBarLanes(events: SculkEvents, private val tasks: OwnerTasks) {
    private val lanes = ConcurrentHashMap<UUID, ActionBarLane>()

    init {
        events.listen<PlayerQuitEvent>(EventPriority.MONITOR) { event ->
            lanes.remove(event.player.uniqueId)?.drop()?.forEach { it.onDrop?.invoke() }
        }
    }

    private fun lane(player: Player): ActionBarLane = lanes.computeIfAbsent(player.uniqueId) { ActionBarLane(player::sendActionBar) }

    /** What [player]'s HUD shows in the action bar now; null or empty when it shows nothing. */
    fun hud(player: Player, text: Component?) {
        lane(player).hud(text)
    }

    /** Puts [hold] on [player]'s action bar until [release]. */
    fun hold(player: Player, hold: ActionBarLane.Hold) {
        val lane = lane(player)
        lane.hold(hold)
        keepAlive(player, lane)
    }

    /** Puts [hold] on [player]'s action bar once its turn comes; see [ActionBarLane.queue]. */
    fun queue(player: Player, hold: ActionBarLane.Hold, dropped: () -> Unit, start: () -> Unit) {
        val lane = lane(player)
        lane.queue(hold, dropped) {
            start()
            keepAlive(player, lane)
        }
    }

    fun update(player: Player, hold: ActionBarLane.Hold, text: Component) {
        lanes[player.uniqueId]?.update(hold, text) ?: run { hold.text = text }
    }

    /** Takes [hold] down; with [redraw], what lies beneath it shows at once, even if that is an empty bar. */
    fun release(player: Player, hold: ActionBarLane.Hold, redraw: Boolean) {
        val lane = lanes[player.uniqueId]
        if (lane == null) hold.released = true else lane.release(hold, redraw)
    }

    // The client fades an action bar after three seconds, so a hold not redrawn for two is sent again.
    private fun keepAlive(player: Player, lane: ActionBarLane) {
        if (!lane.startKeepAlive()) return
        tasks.onEntity(player, delayTicks = KEEP_ALIVE_TICKS, refused = { lane.stopKeepAlive() }) {
            if (lanes[player.uniqueId] === lane && lane.keepAlive()) {
                lane.stopKeepAlive()
                keepAlive(player, lane)
            } else {
                lane.stopKeepAlive()
            }
        }
    }

    private companion object {
        const val KEEP_ALIVE_TICKS = 40
    }
}

/**
 * One player's action bar: the HUD's line beneath, held messages above it, the highest priority and then
 * the newest showing. Sends only what the player should see. Thread-safe; every call is serialised.
 */
internal class ActionBarLane(private val send: (Component) -> Unit) {
    /** One message held on the bar; [text] may change while it shows. */
    class Hold(val priority: Int, @Volatile var text: Component) {
        internal var order = 0L

        @Volatile var released = false

        // For a queued hold: run when its turn comes, and when its player leaves before then.
        internal var onStart: (() -> Unit)? = null
        internal var onDrop: (() -> Unit)? = null
    }

    private var hud: Component? = null
    private val holds = ArrayList<Hold>(2)
    private val queued = ArrayDeque<Hold>()
    private var counter = 0L
    private var sentSinceCheck = false
    private var keepingAlive = false

    @Synchronized
    fun hud(text: Component?) {
        hud = text?.takeUnless { it == Component.empty() }
        if (holds.isEmpty()) emit(text ?: Component.empty())
    }

    @Synchronized
    fun hold(hold: Hold) {
        if (hold.released) return
        hold.order = counter++
        holds += hold
        if (top() === hold) emit(hold.text)
    }

    @Synchronized
    fun update(hold: Hold, text: Component) {
        hold.text = text
        if (!hold.released && top() === hold) emit(text)
    }

    /**
     * Holds [hold] once its turn comes: after the holds queued before it, and while nothing of its priority or
     * above is held. [start] runs, under this lane's lock, as it begins to show; [dropped] when the lane is dropped first.
     */
    @Synchronized
    fun queue(hold: Hold, dropped: () -> Unit, start: () -> Unit) {
        if (hold.released) return
        hold.onStart = start
        hold.onDrop = dropped
        queued.addLast(hold)
        startQueued()
    }

    /** Forgets the holds still waiting, as their player left, and returns them for their [Hold.onDrop]. */
    @Synchronized
    fun drop(): List<Hold> = queued.toList().also { queued.clear() }

    @Synchronized
    fun release(hold: Hold, redraw: Boolean) {
        hold.released = true
        if (queued.remove(hold)) return
        val wasTop = top() === hold
        if (!holds.remove(hold)) return
        // A queued hold that starts now is the top one and draws itself.
        if (startQueued() || !wasTop) return
        val next = top()
        when {
            next != null -> emit(next.text)
            redraw -> emit(hud ?: Component.empty())
        }
    }

    /** What the player sees now: the top hold's text, else the HUD's line; null for an empty bar. */
    @get:Synchronized
    val showing: Component? get() = top()?.text ?: hud

    /** Sends the top hold again unless something was sent since the last call; false once nothing is held. */
    @Synchronized
    fun keepAlive(): Boolean {
        val top = top() ?: return false
        if (!sentSinceCheck) send(top.text)
        sentSinceCheck = false
        return true
    }

    @Synchronized
    fun startKeepAlive(): Boolean {
        if (keepingAlive) return false
        keepingAlive = true
        sentSinceCheck = false
        return true
    }

    @Synchronized
    fun stopKeepAlive() {
        keepingAlive = false
    }

    // True when the head of the queue started; it shows while nothing of its priority or above is held.
    private fun startQueued(): Boolean {
        val next = queued.firstOrNull() ?: return false
        if (holds.any { it.priority >= next.priority }) return false
        queued.removeFirst()
        hold(next)
        next.onStart?.invoke()
        return true
    }

    private fun emit(text: Component) {
        sentSinceCheck = true
        send(text)
    }

    private fun top(): Hold? {
        var best: Hold? = null
        for (hold in holds) {
            if (best == null || hold.priority > best.priority || (hold.priority == best.priority && hold.order > best.order)) best = hold
        }
        return best
    }
}
