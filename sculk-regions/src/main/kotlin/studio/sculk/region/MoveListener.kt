package studio.sculk.region

import org.bukkit.World
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerTeleportEvent
import studio.sculk.execution.WorldKey

/**
 * Follows walked moves and teleports, which other plugins may refuse or redirect until the event is
 * over. The handlers decide at HIGHEST, once others have decided at their usual priorities, so a later
 * refusal still counts; at MONITOR what happens is settled.
 */
internal class MoveListener(private val tracker: CrossingTracker, private val keyOf: (World) -> WorldKey) : Listener {
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onMove(event: PlayerMoveEvent) {
        val from = event.from
        val to = event.to
        if (from.blockX == to.blockX && from.blockY == to.blockY && from.blockZ == to.blockZ && from.world == to.world) return
        if (!propose(event, CrossingCause.MOVE)) event.isCancelled = true
    }

    // A move redirected after onMove becomes a teleport with an event of its own, which decides and settles it.
    @EventHandler(priority = EventPriority.MONITOR)
    fun onMoved(event: PlayerMoveEvent) {
        if (event.isCancelled) tracker.withdraw(event.player) else settle(event)
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onTeleport(event: PlayerTeleportEvent) {
        if (!propose(event, CrossingCause.TELEPORT)) event.isCancelled = true
    }

    // A teleport redirected after onTeleport has no second event, so its new destination is decided here.
    @EventHandler(priority = EventPriority.MONITOR)
    fun onTeleported(event: PlayerTeleportEvent) {
        when {
            event.isCancelled -> tracker.withdraw(event.player)
            !settle(event) && !update(event, CrossingCause.TELEPORT) -> event.isCancelled = true
        }
    }

    private fun propose(event: PlayerMoveEvent, cause: CrossingCause): Boolean =
        event.to.let { to -> tracker.propose(event.player, keyOf(to.world ?: return true), to.x, to.y, to.z, cause) }

    private fun settle(event: PlayerMoveEvent): Boolean =
        event.to.let { to -> tracker.settle(event.player, keyOf(to.world ?: return true), to.x, to.y, to.z) }

    private fun update(event: PlayerMoveEvent, cause: CrossingCause): Boolean =
        event.to.let { to -> tracker.update(event.player, keyOf(to.world ?: return true), to.x, to.y, to.z, cause) }
}
