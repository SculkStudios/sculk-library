package studio.sculk.effect.packets

import org.bukkit.Location
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.effect.WaypointSpec
import studio.sculk.execution.SculkScope
import studio.sculk.packet.Packets
import studio.sculk.paper.PaperRuntime
import java.util.UUID

/**
 * Waypoints at a place on chosen players' locator bars (Minecraft 1.21.6 and later), which Paper
 * cannot draw without an entity (ADR-0035). Each viewer's client is sent the waypoint while they are
 * in its world and within [WaypointSpec.range] of it, and told to forget it otherwise; no entity is
 * spawned, nothing is saved, and other players never see it.
 *
 * Thread-safe: every call returns at once. Each viewer's position is read on their own thread every
 * [CHECK_TICKS], so a viewer who walks into range, changes world, leaves or rejoins gets the waypoint
 * within that time; packets go out from that thread. Everything ends when the scope closes.
 */
@SculkExperimental
public interface PositionalWaypoints {
    /** Whether this server and packet backend can send waypoints: false before 1.21.6, and over ProtocolLib 5.4.0. */
    public val isAvailable: Boolean

    /** The waypoints shown here and not closed. */
    public val shown: Collection<PositionalWaypoint>

    /**
     * Shows a waypoint at the block of [at], drawn as [waypoint] says, to [viewers], online now or
     * later. Fails with [SculkFailure.UnsupportedCapability] when [isAvailable] is false. Throws
     * [IllegalArgumentException] for a location without a world and [IllegalStateException] once the
     * scope has closed.
     */
    public fun show(
        at: Location,
        waypoint: WaypointSpec = WaypointSpec(),
        viewers: Collection<UUID> = emptyList(),
    ): SculkResult<PositionalWaypoint>

    @SculkExperimental
    public companion object {
        /** How often each viewer's distance to their waypoints is checked. */
        public const val CHECK_TICKS: Long = 10

        /**
         * Waypoints over the packet backend [Packets] finds for [runtime], ending with [scope]. Without a
         * backend, or on a server or backend that cannot send waypoints, an
         * [UnsupportedCapability][SculkFailure.UnsupportedCapability] saying so.
         */
        public fun find(runtime: PaperRuntime, scope: SculkScope = runtime.scope): SculkResult<PositionalWaypoints> =
            when (val found = Packets(runtime, scope)) {
                is SculkResult.Success -> {
                    val waypoints = PacketWaypointEngine(found.value, scope)
                    if (waypoints.isAvailable) SculkResult.success(waypoints) else PacketWaypointEngine.unavailable(found.value.backend)
                }

                is SculkFailure -> SculkFailure.UnsupportedCapability(
                    "Waypoints at a place",
                    "no packet backend: ${(found as? SculkFailure.UnsupportedCapability)?.reason ?: found.message}",
                    hint = "Show an entity with Effects.waypoints instead, or install PacketEvents and add sculk-packets-packetevents.",
                )
            }
    }
}

/** One waypoint at a place. Closing removes it from every client; closing twice does nothing. */
@SculkExperimental
public interface PositionalWaypoint : SculkHandle {
    /** What clients know it by. */
    public val id: UUID
    public val waypoint: WaypointSpec

    /** A copy of where it points. */
    public val location: Location

    /** The players it is shown to, whether or not they are in range. */
    public val viewers: Set<UUID>

    /** Whether it is still shown. */
    public val isOpen: Boolean

    /** Adds [viewer]; their client gets it once they are in range. */
    public fun show(viewer: UUID)

    /** Removes [viewer] and their client's copy. */
    public fun hide(viewer: UUID)

    /** Points at [to] instead, in the same world or another; clients in range are updated at once. */
    public fun move(to: Location)
}

/**
 * Positional waypoints over [packets], ending when [scope] closes; [scope] must run on a Paper
 * runtime, whose players' threads it reads positions on. [PositionalWaypoints.find] looks the backend up as well.
 */
@SculkExperimental
public fun PositionalWaypoints(packets: Packets, scope: SculkScope): PositionalWaypoints = PacketWaypointEngine(packets, scope)
