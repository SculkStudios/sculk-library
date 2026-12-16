package studio.sculk.paper

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import studio.sculk.ResourceScope
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkInternal
import studio.sculk.event.EventPriority
import studio.sculk.event.SculkEvents
import studio.sculk.event.listen
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Tells Sculk's own modules that a player respawned or is in another world, once per change and on
 * that player's thread. Paper announces both with [PlayerRespawnEvent] and [PlayerChangedWorldEvent].
 * Folia and Canvas fire neither, so there both are read from the player leaving one world and entering
 * the next. A server's one source is the only one listened to, so nothing is reported twice should
 * Folia fire Paper's events one day.
 *
 * On Folia and Canvas a report comes while the server still places the player: their client was told of
 * the new world and has none of its chunks or entities yet, their location is the new one, and the
 * server refuses to teleport or remove them until the report returns.
 */
@SculkInternal
public class PlayerArrivals(
    private val events: SculkEvents,
    private val regionized: Boolean,
    private val online: () -> Collection<Player>,
) {
    /**
     * Calls [respawned] with where a dead player comes back, which on Paper is not their location yet, and
     * [changedWorld] with the world a player left, until [scope] closes. A respawn in another world is
     * reported as both, the respawn first; on Folia and Canvas, leaving the End through its exit portal
     * is only a world change.
     */
    public fun follow(
        scope: ResourceScope,
        priority: EventPriority = EventPriority.MONITOR,
        respawned: (player: Player, to: Location) -> Unit = { _, _ -> },
        changedWorld: (player: Player, from: World) -> Unit,
    ): SculkHandle {
        val handles = if (regionized) derive(priority, respawned, changedWorld) else announce(priority, respawned, changedWorld)
        @OptIn(SculkExperimental::class)
        return scope.ownedHandle { handles.forEach(SculkHandle::close) }
    }

    private fun announce(
        priority: EventPriority,
        respawned: (Player, Location) -> Unit,
        changedWorld: (Player, World) -> Unit,
    ): List<SculkHandle> = listOf(
        events.listen<PlayerRespawnEvent>(priority) { respawned(it.player, it.respawnLocation) },
        events.listen<PlayerChangedWorldEvent>(priority) { changedWorld(it.player, it.from) },
    )

    /** The world a player is in or last left, and whether they were dead when they left it. */
    private class Stay(val world: World, val died: Boolean)

    private fun derive(
        priority: EventPriority,
        respawned: (Player, Location) -> Unit,
        changedWorld: (Player, World) -> Unit,
    ): List<SculkHandle> {
        // One entry per online player, from their first world to their quit; the removal that follows a quit adds none.
        val stays = ConcurrentHashMap<UUID, Stay>()
        val handles = listOf(
            events.listen<EntityRemoveFromWorldEvent>(priority) { event ->
                val player = event.entity as? Player ?: return@listen
                // A respawn takes the player out of the world before it heals them; a teleport refuses the dead.
                stays.computeIfPresent(player.uniqueId) { _, stay -> Stay(stay.world, player.health <= 0.0) }
            },
            events.listen<EntityAddToWorldEvent>(priority) { event ->
                val player = event.entity as? Player ?: return@listen
                val left = stays.put(player.uniqueId, Stay(event.world, died = false)) ?: return@listen
                try {
                    if (left.died) respawned(player, player.location)
                } finally {
                    if (left.world.uid != event.world.uid) changedWorld(player, left.world)
                }
            },
            events.listen<PlayerQuitEvent>(EventPriority.MONITOR) { stays -= it.player.uniqueId },
        )
        online().forEach { player ->
            stays.putIfAbsent(player.uniqueId, Stay(player.world, died = false))
            // They are disconnected before their quit is announced, so a quit missed above shows here.
            if (!player.isConnected) stays -= player.uniqueId
        }
        return handles
    }
}
