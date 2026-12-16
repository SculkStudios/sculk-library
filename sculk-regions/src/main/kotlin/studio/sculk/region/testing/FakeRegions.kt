package studio.sculk.region.testing

import kotlinx.coroutines.CoroutineStart
import org.bukkit.Location
import org.bukkit.entity.Player
import studio.sculk.annotation.SculkExperimental
import studio.sculk.event.SculkEvents
import studio.sculk.execution.SculkScope
import studio.sculk.execution.WorldKey
import studio.sculk.region.CrossingCause
import studio.sculk.region.CrossingEvents
import studio.sculk.region.CrossingTracker
import studio.sculk.region.RegionIndex
import studio.sculk.region.RegionSet
import studio.sculk.region.Regions
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A [Regions] for tests, without a server: the test moves players and the same tracking the server
 * uses fires [events][Regions.events], so handlers are tested as they will run. Listen handlers run
 * inside [move] before it returns; observers start in [scope] and run until their first suspension
 * before it returns. Changing [index] re-examines the players it touched, as on a server.
 *
 * Players are told apart by `uniqueId`, the only member of [Player] the fake reads; any test double
 * that answers it will do.
 *
 * ```kotlin
 * val regions = FakeRegions(runtime.scope)
 * regions.index.put(Region("spawn", Cuboid.between(world, -10, 0, -10, 10, 100, 10)))
 * regions.join(player, world, 50.0, 64.0, 50.0)
 * assertTrue(regions.move(player, world, 0.0, 64.0, 0.0))
 * assertEquals(listOf("spawn"), regions.regions(player).names)
 * ```
 */
@SculkExperimental
public class FakeRegions(override val scope: SculkScope, override val index: RegionIndex = RegionIndex()) : Regions {
    private class Position(val player: Player, val world: WorldKey, val x: Double, val y: Double, val z: Double)

    private val failed = CopyOnWriteArrayList<Throwable>()
    private val positions = ConcurrentHashMap<UUID, Position>()

    /** What handlers threw, in order; a server would log each and carry on. */
    public val failures: List<Throwable> get() = failed.toList()

    private val crossings = CrossingEvents(
        scope,
        start = { _, run -> scope.launch(start = CoroutineStart.UNDISPATCHED) { run() } },
        onFailure = { _, failure -> failed += failure },
    )

    override val events: SculkEvents get() = crossings

    private val tracker = CrossingTracker(index, crossings)

    init {
        val unwatch = index.onChange { worlds ->
            positions.values.filter { it.world in worlds }.forEach { at ->
                tracker.update(at.player, at.world, at.x, at.y, at.z, CrossingCause.REGIONS_CHANGED)
            }
        }
        scope.resources.onClose { unwatch() }
    }

    /** [player] joining at [x], [y], [z] of [world]. */
    public fun join(player: Player, world: WorldKey, x: Double, y: Double, z: Double) {
        move(player, world, x, y, z, CrossingCause.JOIN)
    }

    /**
     * [player] arriving at [x], [y], [z] of [world] for [cause]. Returns false when a handler refused
     * a crossing; the player then stays where they were, as on a server.
     */
    public fun move(player: Player, world: WorldKey, x: Double, y: Double, z: Double, cause: CrossingCause = CrossingCause.MOVE): Boolean {
        require(cause != CrossingCause.QUIT) { "Use quit to make a player leave the server." }
        return tracker.update(player, world, x, y, z, cause) {
            // Index changes inside observers must see the position that actually committed.
            positions[player.uniqueId] = Position(player, world, x, y, z)
        }
    }

    /** [player] leaving the server, and so every region they were in. */
    public fun quit(player: Player) {
        val at = positions.remove(player.uniqueId) ?: return
        tracker.update(player, at.world, at.x, at.y, at.z, CrossingCause.QUIT)
    }

    override fun regions(player: Player): RegionSet = tracker.regions(player.uniqueId)

    override fun at(location: Location): RegionSet {
        val world = location.world ?: return RegionSet.EMPTY
        return index.at(WorldKey(world.key.asString()), location.x, location.y, location.z)
    }
}
