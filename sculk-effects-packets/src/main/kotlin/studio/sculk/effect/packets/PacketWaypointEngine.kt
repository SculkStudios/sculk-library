package studio.sculk.effect.packets

import kotlinx.coroutines.Job
import org.bukkit.Bukkit
import org.bukkit.Location
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.effect.WaypointSpec
import studio.sculk.execution.EntityResult
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.execution.delayTicks
import studio.sculk.packet.BlockPosition
import studio.sculk.packet.PacketType
import studio.sculk.packet.Packets
import studio.sculk.packet.TrackedWaypoint
import studio.sculk.paper.withEntity
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Where a viewer or a waypoint is: a world and a point in it. */
internal data class Place(val world: UUID, val x: Double, val y: Double, val z: Double) {
    fun distanceSquared(other: Place): Double =
        (x - other.x).let { it * it } + (y - other.y).let { it * it } + (z - other.z).let { it * it }

    companion object {
        fun of(location: Location): Place =
            Place(requireNotNull(location.world) { "a waypoint needs a world" }.uid, location.x, location.y, location.z)
    }
}

/** What one check of a viewer does to their client's copy of a waypoint. Pure, so tested without a server. */
internal object WaypointRules {
    enum class Step { TRACK, UNTRACK, FORGET, STAY }

    /**
     * [tracked] is the world the viewer's client got the waypoint in, or null; [viewer] where they are
     * now, null when offline. A changed world sends it again: the client drops waypoints with its level.
     */
    fun step(tracked: UUID?, viewer: Place?, waypoint: Place, range: Double): Step = when {
        viewer == null -> if (tracked != null) Step.FORGET else Step.STAY
        reaches(viewer, waypoint, range) -> if (tracked == viewer.world) Step.STAY else Step.TRACK
        tracked != null -> Step.UNTRACK
        else -> Step.STAY
    }

    fun reaches(viewer: Place, waypoint: Place, range: Double): Boolean =
        viewer.world == waypoint.world && viewer.distanceSquared(waypoint) <= range * range
}

/** Where a viewer is, and which [client] of theirs that is: another object for every time they join. */
internal class Seen(val client: Any, val place: Place)

/**
 * Hands [use] where a viewer is, or null when they are offline, on that viewer's own thread while
 * they are online; a suspending call that returns once [use] ran.
 */
internal typealias ViewerPlace = suspend (viewer: UUID, use: (Seen?) -> Unit) -> Unit

private val ON_VIEWER: ViewerPlace = { viewer, use ->
    val player = Bukkit.getPlayer(viewer)
    if (player == null || withEntity(player) { use(Seen(player, Place.of(player.location))) } is EntityResult.Gone) use(null)
}

/**
 * [PositionalWaypoints] over a [Packets]. Each viewer has one [Watcher], which compares what they are shown with what
 * their client has and sends the difference. What a client gets is sent on its viewer's own thread, right after they
 * were asked where they are; only taking a waypoint away, which means the same in any world, is sent from any thread.
 */
internal class PacketWaypointEngine(private val packets: Packets, parent: SculkScope, private val onViewer: ViewerPlace = ON_VIEWER) :
    PositionalWaypoints {
    private val scope = parent.child("positional-waypoints")
    private val open = ConcurrentHashMap.newKeySet<Shown>()
    private val watchers = ConcurrentHashMap<UUID, Watcher>()

    override val isAvailable: Boolean = packets.canSend(PacketType.TRACKED_WAYPOINT)

    override val shown: Collection<PositionalWaypoint> get() = open.toList()

    init {
        scope.resources.onClose { open.toList().forEach { it.close() } }
    }

    override fun show(at: Location, waypoint: WaypointSpec, viewers: Collection<UUID>): SculkResult<PositionalWaypoint> {
        val place = Place.of(at)
        if (!isAvailable) return unavailable(packets.backend)
        val shown = Shown(place, waypoint)
        open += shown
        viewers.forEach(shown::show)
        // Checked once it is listed: a scope that closes from here on takes it along.
        if (scope.resources.isClosed) {
            shown.close()
            error("the waypoints' scope is closed; the waypoint would never be removed")
        }
        return SculkResult.success(shown)
    }

    /** [viewer] got a new level, whose client may have kept or dropped its waypoints: each is sent again or taken away. */
    fun newLevel(viewer: UUID) {
        watchers[viewer]?.newLevel()
    }

    private fun watch(viewer: UUID, shown: Shown) {
        // A watcher that just lost its last waypoint takes no more; the next one is fresh.
        while (!watchers.computeIfAbsent(viewer, ::Watcher).add(shown)) Thread.onSpinWait()
    }

    // Null once the scope closed, which takes every waypoint away.
    private fun launch(work: suspend () -> Unit): Job? = try {
        scope.launch(scope.execution.dispatcher(ExecutionContext.Async)) { work() }
    } catch (_: IllegalStateException) {
        null
    }

    private inner class Shown(@Volatile var place: Place, override val waypoint: WaypointSpec) : PositionalWaypoint {
        override val id: UUID = UUID.randomUUID()

        // Orders shows, hides and the close; taken before a watcher's lock, never inside it, and never held while sending.
        private val lock = Any()
        private val watching = ConcurrentHashMap.newKeySet<UUID>()

        @Volatile private var closed = false

        override val location: Location get() = place.let { Location(Bukkit.getWorld(it.world), it.x, it.y, it.z) }
        override val viewers: Set<UUID> get() = watching.toSet()
        override val isOpen: Boolean get() = !closed

        override fun show(viewer: UUID) {
            synchronized(lock) { if (!closed && watching.add(viewer)) watch(viewer, this) }
        }

        override fun hide(viewer: UUID) {
            val watcher = synchronized(lock) { if (watching.remove(viewer)) watchers[viewer]?.also { it.remove(this) } else null }
            watcher?.takeAway()
        }

        override fun move(to: Location) {
            place = Place.of(to)
            watching.forEach { watchers[it]?.checkSoon() }
        }

        override fun close() {
            val left = synchronized(lock) {
                if (closed) return
                closed = true
                open -= this
                watching.mapNotNull { watchers[it] }.onEach { it.remove(this) }.also { watching.clear() }
            }
            left.forEach { it.takeAway() }
        }

        /** Whether [viewer] was sent it. */
        fun send(viewer: UUID, action: TrackedWaypoint.Action, at: Place): Boolean {
            val block = BlockPosition(Math.floor(at.x).toInt(), Math.floor(at.y).toInt(), Math.floor(at.z).toInt())
            val packet = TrackedWaypoint(action, id, waypoint.style.key.asString(), waypoint.color?.asRGB(), block)
            return packets.send(viewer, packet) is SculkResult.Success
        }

        override fun toString(): String = "PositionalWaypoint($id at ${place.x}, ${place.y}, ${place.z})"
    }

    /** What a client has of one waypoint: the world it got it in, and where it points there. */
    private class Copy(val world: UUID, val at: Place)

    /** One packet of a waypoint that its client's copy still differs by. */
    private class Change(val action: TrackedWaypoint.Action, val at: Place)

    /** One viewer and the waypoints shown to them: their position is read once for all of them, every [PositionalWaypoints.CHECK_TICKS]. */
    private inner class Watcher(private val viewer: UUID) {
        // All guarded by this watcher. Copies follow what was sent, so a packet that failed is a difference the next check finds.
        private val wanted = LinkedHashSet<Shown>()
        private val copies = LinkedHashMap<Shown, Copy>()
        private var client: Any? = null

        // Counts the client's levels: what was decided in one is not sent in the next.
        private var level = 0
        private var checks: Job? = null
        private var ended = false

        // One thread sends at a time, never under the lock, since a guard of the packet may hide or close a waypoint. A
        // removal asked for meanwhile is left to that thread, and a check that finds it sending to the next check.
        private var sending = false
        private var takesAway = false

        // One check at a time, so no answer ever arrives after a newer one; whoever asks meanwhile gets one more after it.
        private var checking = false
        private var again = false

        /** Starts showing [shown]; false once this watcher has ended. */
        fun add(shown: Shown): Boolean {
            synchronized(this) {
                if (ended) return false
                wanted += shown
                if (checks == null) {
                    checks = launch {
                        while (true) {
                            delayTicks(PositionalWaypoints.CHECK_TICKS)
                            if (claimCheck()) check()
                        }
                    }
                }
            }
            checkSoon()
            return true
        }

        /** Stops showing [shown]; the caller has [takeAway] send it once it holds no lock. */
        fun remove(shown: Shown) {
            synchronized(this) { wanted -= shown }
        }

        fun newLevel() {
            synchronized(this) {
                level++
                copies.replaceAll { _, copy -> Copy(UNSURE, copy.at) }
            }
            checkSoon()
        }

        /** Checks once before the next interval; however often it is asked, one check runs and one waits at most. */
        fun checkSoon() {
            if (claimCheck()) launch(::check)
        }

        private fun claimCheck(): Boolean = synchronized(this) {
            if (checking) again = true
            !checking.also { checking = true }
        }

        private suspend fun check() {
            try {
                do {
                    synchronized(this) { again = false }
                    onViewer(viewer, ::seen)
                } while (synchronized(this) { again.also { checking = it } })
            } catch (failure: Throwable) {
                synchronized(this) { checking = false }
                throw failure
            }
        }

        /** Sends the client what it lacks; on the viewer's own thread, which [here] was just read on. */
        private fun seen(here: Seen?) {
            val since = synchronized(this) {
                if (ended || sending) return
                sending = true
                // A client that joined since has nothing, though its player is in the same world at the same place.
                if (here?.client !== client) {
                    client = here?.client
                    copies.clear()
                }
                level
            }
            send(here?.place, since)
        }

        /** Takes what is shown no more from the client, from any thread. */
        fun takeAway() {
            val since = synchronized(this) {
                if (sending) {
                    takesAway = true
                    return
                }
                sending = true
                level
            }
            send(null, since)
        }

        private fun send(here: Place?, since: Int) {
            try {
                do {
                    for (shown in synchronized(this) { (copies.keys + wanted).toList() }) {
                        val change = synchronized(this) { change(shown, here, since) } ?: continue
                        if (shown.send(viewer, change.action, change.at)) synchronized(this) { sent(shown, change, here, since) }
                    }
                } while (synchronized(this) { takesAway.also { takesAway = false } })
            } finally {
                synchronized(this) { rest() }
            }
        }

        // Without knowing where they are, only what is shown no more is taken away.
        private fun change(shown: Shown, here: Place?, since: Int): Change? {
            val copy = copies[shown]
            if (shown !in wanted) return copy?.let { Change(TrackedWaypoint.Action.UNTRACK, it.at) }
            if (here == null || since != level) return null
            val place = shown.place
            return when (WaypointRules.step(copy?.world, here, place, shown.waypoint.range)) {
                WaypointRules.Step.TRACK -> Change(TrackedWaypoint.Action.TRACK, place)

                WaypointRules.Step.UNTRACK -> copy?.let { Change(TrackedWaypoint.Action.UNTRACK, it.at) }

                WaypointRules.Step.FORGET, WaypointRules.Step.STAY ->
                    if (copy != null && copy.at != place) Change(TrackedWaypoint.Action.UPDATE, place) else null
            }
        }

        private fun sent(shown: Shown, change: Change, here: Place?, since: Int) {
            if (change.action == TrackedWaypoint.Action.UNTRACK || here == null) {
                copies -= shown
            } else {
                copies[shown] = Copy(if (since == level) here.world else UNSURE, change.at)
            }
        }

        // Under lock, with everything sent: only now may a fresh watcher take over.
        private fun rest() {
            sending = false
            takesAway = false
            if (wanted.isNotEmpty() || copies.isNotEmpty() || ended) return
            ended = true
            checks?.cancel()
            watchers.remove(viewer, this)
        }
    }

    companion object {
        // No world's id: the client may still have the waypoint from the level it just left.
        private val UNSURE = UUID(0, 0)

        fun unavailable(backend: String): SculkFailure.UnsupportedCapability = SculkFailure.UnsupportedCapability(
            "Waypoints at a place",
            "$backend cannot send waypoint packets on this server; Minecraft has them from 1.21.6",
            hint = "Show an entity with Effects.waypoints from 1.21.6; over ProtocolLib, waypoints need its 26.x development build.",
        )
    }
}
