package studio.sculk.effect.packets

import org.bukkit.Location
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerRespawnEvent
import studio.sculk.SculkFailure
import studio.sculk.SculkHandle
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.effect.WaypointSpec
import studio.sculk.execution.SculkScope
import studio.sculk.packet.Packets
import studio.sculk.packet.packets
import studio.sculk.paper.PaperRuntime
import java.util.UUID

/**
 * Waypoints at a place on chosen players' locator bars (Minecraft 1.21.6 and later), which Paper
 * cannot draw without an entity. Each viewer's client is sent the waypoint while they are
 * in its world and within [WaypointSpec.range] of it, and told to forget it otherwise; no entity is
 * spawned, nothing is saved, and other players never see it.
 *
 * Thread-safe: every call returns at once. Each viewer's position is read on their own thread every
 * [CHECK_TICKS], once however many waypoints they have, so a viewer who walks into range, changes
 * world, leaves or rejoins gets the waypoint within that time. What a check decides is sent from that
 * thread; hiding and closing send from the caller's, or behind what is being sent to that viewer just
 * then. A packet the backend fails to send is sent again by the next check. Everything ends when the scope closes.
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
        public const val CHECK_TICKS: Int = 10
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

    /**
     * Points at [to] instead, in the same world or another. Each viewer is checked again on their next
     * tick: clients in range are updated, and those no longer in range or in its world lose it.
     */
    public fun move(to: Location)
}

/**
 * Positional waypoints over [packets], ending when [scope] closes; [scope] must run on a Paper
 * runtime, whose players' threads it reads positions on. [positionalWaypoints] looks the backend up as well,
 * and hears of world changes from the server: this one learns of them from its checks, so it misses a player
 * who goes to another world and back between two of them.
 */
@SculkExperimental
public fun PositionalWaypoints(packets: Packets, scope: SculkScope): PositionalWaypoints = PacketWaypointEngine(packets, scope)

// On the player's own thread, as the checks are, so a check never mixes the old level with the new.
private class Levels(private val waypoints: PacketWaypointEngine) : Listener {
    @EventHandler(priority = EventPriority.MONITOR)
    fun onWorldChange(event: PlayerChangedWorldEvent) = waypoints.newLevel(event.player.uniqueId)

    @EventHandler(priority = EventPriority.MONITOR)
    fun onRespawn(event: PlayerRespawnEvent) = waypoints.newLevel(event.player.uniqueId)
}

/**
 * Positional waypoints over the runtime's one [Packets] engine, ending with [runtime]. Without a
 * backend, or on a server or backend that cannot send waypoints, an
 * [UnsupportedCapability][SculkFailure.UnsupportedCapability] saying so.
 */
@SculkExperimental
public fun positionalWaypoints(runtime: PaperRuntime): SculkResult<PositionalWaypoints> = when (val found = packets(runtime)) {
    is SculkResult.Success -> {
        val waypoints = PacketWaypointEngine(found.value, runtime.scope)
        if (waypoints.isAvailable) {
            val levels = Levels(waypoints)
            runtime.plugin.server.pluginManager.registerEvents(levels, runtime.plugin)
            runtime.scope.resources.onClose { HandlerList.unregisterAll(levels) }
            SculkResult.success(waypoints)
        } else {
            PacketWaypointEngine.unavailable(found.value.backend)
        }
    }

    is SculkFailure -> SculkFailure.UnsupportedCapability(
        "Waypoints at a place",
        "no packet backend: ${(found as? SculkFailure.UnsupportedCapability)?.reason ?: found.message}",
        hint = "Show an entity with Effects.waypoints instead, or install PacketEvents and add sculk-packets-packetevents.",
    )
}
