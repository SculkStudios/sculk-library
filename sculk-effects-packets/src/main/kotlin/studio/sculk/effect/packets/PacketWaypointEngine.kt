package studio.sculk.effect.packets

import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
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
import java.util.concurrent.atomic.AtomicBoolean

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

/** [PositionalWaypoints] over a [Packets]. */
internal class PacketWaypointEngine(private val packets: Packets, parent: SculkScope) : PositionalWaypoints {
    private val scope = parent.child("positional-waypoints")
    private val open = ConcurrentHashMap.newKeySet<Shown>()

    override val isAvailable: Boolean = packets.canSend(PacketType.TRACKED_WAYPOINT)

    override val shown: Collection<PositionalWaypoint> get() = open.toList()

    init {
        scope.resources.onClose { open.toList().forEach { it.close() } }
    }

    override fun show(at: Location, waypoint: WaypointSpec, viewers: Collection<UUID>): SculkResult<PositionalWaypoint> {
        val place = Place.of(at)
        if (!isAvailable) return unavailable(packets.backend)
        check(!scope.resources.isClosed) { "the waypoints' scope is closed; the waypoint would never be removed" }
        val shown = Shown(place, waypoint)
        open += shown
        viewers.forEach(shown::show)
        return SculkResult.success(shown)
    }

    private inner class Shown(@Volatile private var place: Place, override val waypoint: WaypointSpec) : PositionalWaypoint {
        override val id: UUID = UUID.randomUUID()
        private val closed = AtomicBoolean()
        private val checks = ConcurrentHashMap<UUID, Job>()

        // The world each viewer's client got the waypoint in.
        private val tracked = ConcurrentHashMap<UUID, UUID>()

        override val location: Location get() = place.let { Location(Bukkit.getWorld(it.world), it.x, it.y, it.z) }
        override val viewers: Set<UUID> get() = checks.keys.toSet()
        override val isOpen: Boolean get() = !closed.get()

        override fun show(viewer: UUID) {
            if (closed.get()) return
            checks.computeIfAbsent(viewer) { scope.launch(scope.execution.dispatcher(ExecutionContext.Async)) { watch(viewer) } }
        }

        override fun hide(viewer: UUID) {
            checks.remove(viewer)?.cancel()
            if (tracked.remove(viewer) != null) send(viewer, TrackedWaypoint.Action.UNTRACK)
        }

        override fun move(to: Location) {
            place = Place.of(to)
            tracked.keys.forEach { send(it, TrackedWaypoint.Action.UPDATE) }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            open -= this
            checks.values.forEach { it.cancel() }
            checks.clear()
            tracked.keys.toList().forEach { send(it, TrackedWaypoint.Action.UNTRACK) }
            tracked.clear()
        }

        private suspend fun watch(viewer: UUID) {
            while (!closed.get()) {
                val here = Bukkit.getPlayer(viewer)?.let { player ->
                    (withEntity(player) { Place.of(player.location) } as? EntityResult.Ran)?.value
                }
                when (WaypointRules.step(tracked[viewer], here, place, waypoint.range)) {
                    WaypointRules.Step.TRACK -> if (here != null) {
                        tracked[viewer] = here.world
                        send(viewer, TrackedWaypoint.Action.TRACK)
                    }

                    WaypointRules.Step.UNTRACK -> if (tracked.remove(viewer) != null) send(viewer, TrackedWaypoint.Action.UNTRACK)

                    WaypointRules.Step.FORGET -> tracked.remove(viewer)

                    WaypointRules.Step.STAY -> {}
                }
                delayTicks(PositionalWaypoints.CHECK_TICKS)
            }
        }

        // A viewer who left meanwhile gets nothing, which is what their client already has.
        private fun send(viewer: UUID, action: TrackedWaypoint.Action) {
            val at = place
            val block = BlockPosition(Math.floor(at.x).toInt(), Math.floor(at.y).toInt(), Math.floor(at.z).toInt())
            packets.send(viewer, TrackedWaypoint(action, id, waypoint.style.key.asString(), waypoint.color?.asRGB(), block))
        }

        override fun toString(): String = "PositionalWaypoint($id at ${place.x}, ${place.y}, ${place.z})"
    }

    companion object {
        fun unavailable(backend: String): SculkFailure.UnsupportedCapability = SculkFailure.UnsupportedCapability(
            "Waypoints at a place",
            "$backend cannot send waypoint packets on this server; Minecraft has them from 1.21.6",
            hint = "Show an entity with Effects.waypoints from 1.21.6; over ProtocolLib, waypoints need its 26.x development build.",
        )
    }
}
