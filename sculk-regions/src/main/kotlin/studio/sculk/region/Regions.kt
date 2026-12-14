package studio.sculk.region

import kotlinx.coroutines.CoroutineStart
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.HandlerList
import org.bukkit.event.Listener
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerJoinEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.event.player.PlayerTeleportEvent
import org.bukkit.event.vehicle.VehicleMoveEvent
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.SculkEvents
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.paper.PaperRuntime
import studio.sculk.paper.ref
import studio.sculk.paper.service
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * A plugin's regions and the players moving through them. One per plugin, from [Regions]; it follows
 * every online player until [scope] closes.
 *
 * [events] fires [RegionEntered] and [RegionLeft] as players cross a region's boundary by moving,
 * teleporting, riding, joining, respawning, changing world or quitting, and when the [index] changes
 * around them. A player is re-examined only when they reach another block, so standing still or
 * turning costs nothing.
 *
 * ```kotlin
 * regions.events.listen<RegionEntered> { entry ->
 *     if (entry.region.flag(LOCKED) == true) entry.isCancelled = true
 * }
 * regions.events.observe<RegionLeft> { exit -> exit.player.sendMessage(text.render("<muted>Bye!")) }
 * ```
 *
 * `listen` handlers run on the player's thread while the move is being decided, after other plugins
 * decided it at their usual priorities, and may refuse a move or a teleport; `observe` handlers start
 * on the player's thread once the crossing has happened. Thread-safe: every member may be called from
 * any thread.
 */
@SculkExperimental
public interface Regions {
    /** The scope that owns the handlers and the player tracking: the runtime's own. */
    public val scope: SculkScope

    /** The regions players are followed through. Changing it re-examines the players in the worlds it touched. */
    public val index: RegionIndex

    /** [RegionEntered] and [RegionLeft], and nothing else: registering any other event type throws [IllegalArgumentException]. */
    public val events: SculkEvents

    /** The regions [player] is in as of their last crossing, highest priority first; none for a player not followed. */
    public fun regions(player: Player): RegionSet

    /** The regions holding the block at [location], from the index; none for a location without a world. */
    public fun at(location: Location): RegionSet
}

/** The [Regions] of [runtime]'s plugin: made on the first call, the same instance on every later one, closed with the runtime. */
@SculkExperimental
public fun Regions(runtime: PaperRuntime): Regions = runtime.service(PaperRegions::class) { PaperRegions(runtime) }

/** [Regions] on Paper, Folia and Canvas: every player event it handles arrives on that player's thread. */
internal class PaperRegions(private val runtime: PaperRuntime) : Regions {
    override val scope: SculkScope = runtime.scope
    override val index: RegionIndex = RegionIndex()
    override val events: CrossingEvents = CrossingEvents(
        scope,
        start = { crossing, run ->
            val home = scope.execution.dispatcher(ExecutionContext.Entity(crossing.player.ref))
            scope.launch(home, CoroutineStart.UNDISPATCHED) { run() }
        },
        onFailure = { type, failure -> runtime.log.error("A ${type.simpleName} handler in ${runtime.name} failed.", failure) },
    )
    private val tracker = CrossingTracker(index, events)
    private val worldKeys = ConcurrentHashMap<UUID, WorldKey>()

    private val listener = object : Listener {
        // HIGHEST: other plugins have decided the move, so a crossing is fired only for a move that will happen.
        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        fun onMove(event: PlayerMoveEvent) {
            val from = event.from
            val to = event.to
            if (from.blockX == to.blockX && from.blockY == to.blockY && from.blockZ == to.blockZ && from.world == to.world) return
            if (!update(event.player, to, CrossingCause.MOVE)) event.isCancelled = true
        }

        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        fun onTeleport(event: PlayerTeleportEvent) {
            if (!update(event.player, event.to, CrossingCause.TELEPORT)) event.isCancelled = true
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        fun onVehicleMove(event: VehicleMoveEvent) {
            val from = event.from
            val to = event.to
            if (from.blockX == to.blockX && from.blockY == to.blockY && from.blockZ == to.blockZ) return
            event.vehicle.passengers.forEach { if (it is Player) update(it, to, CrossingCause.VEHICLE) }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onJoin(event: PlayerJoinEvent) {
            update(event.player, event.player.location, CrossingCause.JOIN)
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onRespawn(event: PlayerRespawnEvent) {
            update(event.player, event.respawnLocation, CrossingCause.RESPAWN)
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onWorldChange(event: PlayerChangedWorldEvent) {
            update(event.player, event.player.location, CrossingCause.WORLD_CHANGE)
        }

        @EventHandler(priority = EventPriority.MONITOR)
        fun onQuit(event: PlayerQuitEvent) {
            update(event.player, event.player.location, CrossingCause.QUIT)
        }
    }

    private val unwatch = index.onChange(::reexamine)

    init {
        runtime.plugin.server.pluginManager.registerEvents(listener, runtime.plugin)
        scope.resources.onClose {
            HandlerList.unregisterAll(listener)
            unwatch()
            tracker.clear()
        }
        Bukkit.getOnlinePlayers().forEach { player ->
            runtime.ownerTasks.onEntity(player) { if (player.isOnline) update(player, player.location, CrossingCause.JOIN) }
        }
    }

    override fun regions(player: Player): RegionSet = tracker.regions(player.uniqueId)

    override fun at(location: Location): RegionSet {
        val world = location.world ?: return RegionSet.EMPTY
        return index.at(keyOf(world), location.x, location.y, location.z)
    }

    private fun update(player: Player, to: Location, cause: CrossingCause): Boolean {
        val world = to.world ?: return true
        return tracker.update(player, keyOf(world), to.x, to.y, to.z, cause)
    }

    // Each move needs its world's key; building the key's text per move would allocate on every block crossed.
    private fun keyOf(world: World): WorldKey = worldKeys.computeIfAbsent(world.uid) { WorldKey(world.key.asString()) }

    private fun reexamine(worlds: Set<WorldKey>) {
        Bukkit.getOnlinePlayers().forEach { player ->
            val known = tracker.world(player.uniqueId)
            if (known != null && known !in worlds) return@forEach
            runtime.ownerTasks.onEntity(player) {
                if (player.isOnline) update(player, player.location, CrossingCause.REGIONS_CHANGED)
            }
        }
    }
}
