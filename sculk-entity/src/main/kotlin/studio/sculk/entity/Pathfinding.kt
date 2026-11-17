package studio.sculk.entity

import kotlinx.coroutines.CancellationException
import org.bukkit.Bukkit
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Mob
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.EntityResult
import studio.sculk.execution.SculkExecutor
import studio.sculk.execution.delayTicks
import studio.sculk.paper.withEntity
import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How [walkTo] ended. */
@SculkExperimental
public enum class WalkResult {
    /** The mob came within the requested distance of the target. */
    ARRIVED,

    /**
     * No path reaches the target: none was found, every path found ended short of it, or the mob
     * was moved to another world. A target beyond the mob's `follow_range` attribute is usually unreachable.
     */
    UNREACHABLE,

    /** The mob was still on its way when the time ran out. */
    TIMED_OUT,

    /** The mob was removed on the way. */
    GONE,
}

/**
 * Walks this mob to [target] with Paper's pathfinder at [speed] (1 is the mob's normal speed) and
 * suspends until it is within [within] blocks, it gives up, or [timeout] passes; the mob stops
 * walking in every case but [WalkResult.ARRIVED], where it stands where the path ended.
 *
 * A search that finds no path, and a path lost on the way because a block changed or a goal of the
 * mob's own took over its navigation, is tried again up to [reroutes] times, [CHECK_TICKS] apart,
 * before the target counts as unreachable. Remove the
 * mob's [com.destroystokyo.paper.entity.ai.GoalType.MOVE] goals ([removeGoals]) for a walk nothing
 * interrupts; a mob without AI does not walk at all.
 *
 * Call from a coroutine in a Sculk scope, on any thread: the walk runs on the thread that owns the
 * mob, following it across regions, and the caller resumes in its own context. Progress is checked
 * every [CHECK_TICKS] ticks. Cancelling the caller stops the mob. Throws [IllegalArgumentException]
 * for a target without a world, or a speed, distance, timeout or reroute count out of range.
 *
 * Not modelled: following a moving target (call again, or use a goal), and flying or swimming
 * paths beyond what the mob's own navigation does.
 */
@SculkExperimental
public suspend fun Mob.walkTo(
    target: Location,
    speed: Double = 1.0,
    within: Double = 1.5,
    timeout: Duration = 30.seconds,
    reroutes: Int = 3,
): WalkResult {
    val goal = target.clone()
    val world = requireNotNull(goal.world) { "A walk needs a target with a world: $target" }
    require(speed > 0.0 && speed.isFinite()) { "speed must be positive, was $speed" }
    require(within > 0.0 && within.isFinite()) { "within must be positive, was $within" }
    require(timeout.isPositive()) { "timeout must be positive, was $timeout" }
    require(reroutes >= 0) { "reroutes must be 0 or more, was $reroutes" }
    val mob = this
    val limit = timeout.inWholeMilliseconds / SculkExecutor.MILLIS_PER_TICK
    val outcome = withEntity(mob) {
        try {
            walk(mob, goal, world, speed, within * within, limit, reroutes)
        } catch (cancelled: CancellationException) {
            // The continuation may have been abandoned off-thread; only the owner may touch the mob.
            if (Bukkit.isOwnedByCurrentRegion(mob)) mob.pathfinder.stopPathfinding()
            throw cancelled
        }
    }
    return when (outcome) {
        is EntityResult.Ran -> outcome.value
        is EntityResult.Gone -> WalkResult.GONE
    }
}

/** How often [walkTo] checks on the mob, in ticks. */
@SculkExperimental
public const val CHECK_TICKS: Long = 2

// Entity thread, inside withEntity: every read and the pathfinder belong to the mob's owner.
private suspend fun walk(
    mob: Mob,
    goal: Location,
    world: World,
    speed: Double,
    withinSquared: Double,
    limit: Long,
    reroutes: Int,
): WalkResult {
    // The first search counts as one attempt: a mob that is not on the ground yet, such as one spawned
    // this tick, cannot path until it lands, so a failed search is retried after the next check.
    var attempts = reroutes + 1
    var waited = 0L
    while (true) {
        if (mob.world != world) return stop(mob, WalkResult.UNREACHABLE)
        if (mob.location.distanceSquared(goal) <= withinSquared) return stop(mob, WalkResult.ARRIVED, halt = false)
        if (waited >= limit) return stop(mob, WalkResult.TIMED_OUT)
        if (!heading(mob, goal, withinSquared)) {
            if (attempts == 0) return stop(mob, WalkResult.UNREACHABLE)
            attempts--
            mob.pathfinder.moveTo(goal, speed)
        }
        delayTicks(CHECK_TICKS)
        waited += CHECK_TICKS
    }
}

/** Whether the mob still follows a path that ends near [goal]. */
private fun heading(mob: Mob, goal: Location, withinSquared: Double): Boolean {
    if (!mob.pathfinder.hasPath()) return false
    val end = mob.pathfinder.currentPath?.finalPoint ?: return false
    // A path ends on a block; allow a block more than the requested distance before calling it someone else's path.
    val slack = sqrt(withinSquared) + 1.0
    return end.world == goal.world && end.distanceSquared(goal) <= slack * slack
}

private fun stop(mob: Mob, result: WalkResult, halt: Boolean = true): WalkResult {
    if (halt) mob.pathfinder.stopPathfinding()
    return result
}
