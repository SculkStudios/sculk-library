package studio.sculk.entity

import com.destroystokyo.paper.entity.ai.Goal
import com.destroystokyo.paper.entity.ai.GoalKey
import com.destroystokyo.paper.entity.ai.GoalType
import org.bukkit.Bukkit
import org.bukkit.NamespacedKey
import org.bukkit.entity.Mob
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import java.util.EnumSet
import java.util.UUID
import java.util.logging.Level

/**
 * A custom mob goal over Paper's Goal API: when it may start, what it does each tick while it runs,
 * and which [types] of control (moving, looking, jumping, targeting) it takes from lower-priority
 * goals. Immutable; each mob gets its own instance of the goal when it is added.
 *
 * Every callback runs on the thread that owns the mob, during its tick. A callback that throws is
 * logged and switches the goal off for that mob, rather than failing the server tick.
 *
 * ```kotlin
 * val guard = mobGoal<Zombie>(NamespacedKey(plugin, "guard_post"), GoalType.MOVE) {
 *     activateWhen { zombie -> zombie.location.distanceSquared(post) > 9.0 }
 *     onStart { zombie -> zombie.pathfinder.moveTo(post) }
 *     onStop { zombie -> zombie.pathfinder.stopPathfinding() }
 * }
 * ```
 *
 * Not modelled: goals that read or replace Minecraft's own goal instances, and brain-driven mobs
 * (villagers, piglins, axolotls and others), whose behaviour Paper's Goal API does not reach.
 */
@SculkExperimental
public class MobGoal<T : Mob> internal constructor(builder: MobGoalBuilder<T>) {
    /** Identifies the goal on a mob: adding a goal with the same key and [type] replaces it. */
    public val key: NamespacedKey = builder.key

    /** The mob class the goal is written for. */
    public val type: Class<T> = builder.type

    public val types: Set<GoalType> = builder.types.toSet()

    internal val activate: (T) -> Boolean = builder.activate
    internal val stayActive: ((T) -> Boolean)? = builder.stayActive
    internal val start: (T) -> Unit = builder.start
    internal val tick: (T) -> Unit = builder.tick
    internal val stop: (T) -> Unit = builder.stop

    internal val goalKey: GoalKey<T> get() = GoalKey.of(type, key)

    init {
        require(types.isNotEmpty()) { "a goal takes at least one kind of control: MOVE, LOOK, JUMP, TARGET or UNKNOWN_BEHAVIOR" }
    }

    override fun toString(): String = "MobGoal($key, ${type.simpleName}, $types)"
}

/** Marks the goal DSL so a nested block cannot reach an outer builder by accident. */
@SculkExperimental
@DslMarker
public annotation class MobGoalDsl

/** Builds a [MobGoal]; see [mobGoal]. */
@SculkExperimental
@MobGoalDsl
public class MobGoalBuilder<T : Mob> internal constructor(
    internal val key: NamespacedKey,
    internal val type: Class<T>,
    internal val types: Set<GoalType>,
) {
    internal var activate: (T) -> Boolean = { false }
    internal var stayActive: ((T) -> Boolean)? = null
    internal var start: (T) -> Unit = {}
    internal var tick: (T) -> Unit = {}
    internal var stop: (T) -> Unit = {}

    /** Whether the goal may start now; asked every tick while it is not running. Without this the goal never runs. */
    public fun activateWhen(condition: (T) -> Boolean) {
        activate = condition
    }

    /** Whether the running goal keeps running; asked every tick. Defaults to the [activateWhen] condition. */
    public fun stayActiveWhile(condition: (T) -> Boolean) {
        stayActive = condition
    }

    /** Runs each time the goal starts, on the mob's thread. */
    public fun onStart(action: (T) -> Unit) {
        start = action
    }

    /** Runs every tick while the goal is running. */
    public fun onTick(action: (T) -> Unit) {
        tick = action
    }

    /** Runs when the goal stops, whether its condition ended it or a higher-priority goal took over. */
    public fun onStop(action: (T) -> Unit) {
        stop = action
    }

    internal fun build(): MobGoal<T> = MobGoal(this)
}

/** Declares a goal for mobs of [type] under [key], taking [types] of control; see [MobGoal]. */
@SculkExperimental
public fun <T : Mob> mobGoal(type: Class<T>, key: NamespacedKey, vararg types: GoalType, build: MobGoalBuilder<T>.() -> Unit): MobGoal<T> =
    MobGoalBuilder(key, type, types.toSet()).apply(build).build()

/** Declares a goal for mobs of type [T]; see [MobGoal]. */
@SculkExperimental
public inline fun <reified T : Mob> mobGoal(
    key: NamespacedKey,
    vararg types: GoalType,
    noinline build: MobGoalBuilder<T>.() -> Unit,
): MobGoal<T> = mobGoal(T::class.java, key, *types, build = build)

/**
 * Adds [goal] at [priority] (lower runs first, as in Minecraft), replacing a goal with the same key.
 * Runs on the thread that owns the mob, which it checks. The goal lasts while this entity object
 * does: a chunk unload and reload or a dimension change builds a new mob without it, which is why
 * goals in an [EntitySpec] are added again by the spawned entity's [EntityHandle].
 */
@SculkExperimental
public fun <T : Mob> T.addGoal(priority: Int, goal: MobGoal<in T>) {
    require(priority >= 0) { "a goal's priority is 0 or more, was $priority" }
    requireOwner(this, "Adding a goal")
    attachGoal(this, priority, goal)
}

/** Removes [goal] if this mob has it. Runs on the thread that owns the mob, which it checks. */
@SculkExperimental
public fun Mob.removeGoal(goal: MobGoal<*>) {
    requireOwner(this, "Removing a goal")
    detachGoal(this, goal)
}

/** Whether this mob has [goal]. Runs on the thread that owns the mob, which it checks. */
@SculkExperimental
public fun Mob.hasGoal(goal: MobGoal<*>): Boolean {
    requireOwner(this, "Reading goals")
    // Paper's goal registry erases the mob type; the key only identifies the goal.
    @Suppress("UNCHECKED_CAST")
    return Bukkit.getMobGoals().hasGoal(this, goal.goalKey as GoalKey<Mob>)
}

/**
 * Removes every goal of [type], Minecraft's own included: [GoalType.MOVE] stops a mob wandering,
 * [GoalType.TARGET] stops it picking fights. Runs on the thread that owns the mob, which it checks.
 */
@SculkExperimental
public fun Mob.removeGoals(type: GoalType) {
    requireOwner(this, "Removing goals")
    Bukkit.getMobGoals().removeAllGoals(this, type)
}

/**
 * A goal a plugin gave one mob through `Entities.goal`, removed when the handle closes, its scope
 * closes or the mob leaves the world. Every member is thread-safe; closing is safe to repeat.
 */
@SculkExperimental
public interface GoalHandle : SculkHandle {
    /** The mob's UUID. */
    public val entity: UUID

    public val goal: MobGoal<*>

    public val priority: Int

    /** True until the goal is removed, or replaced by another goal under the same key. */
    public val isActive: Boolean
}

// The builder's types guarantee the goal fits the mob; Paper's generics cannot say `in T`.
@Suppress("UNCHECKED_CAST")
internal fun attachGoal(mob: Mob, priority: Int, goal: MobGoal<*>): Goal<Mob> {
    val typed = goal as MobGoal<Mob>
    val goals = Bukkit.getMobGoals()
    goals.removeGoal(mob, typed.goalKey)
    return PaperGoal(mob, typed).also { goals.addGoal(mob, priority, it) }
}

// Paper's goal registry erases the mob type; the key only identifies the goal.
@Suppress("UNCHECKED_CAST")
internal fun detachGoal(mob: Mob, goal: MobGoal<*>) {
    Bukkit.getMobGoals().removeGoal(mob, goal.goalKey as GoalKey<Mob>)
}

/** One mob's instance of a [MobGoal]. Entity thread only, as Paper calls it during the mob's tick. */
internal class PaperGoal<T : Mob>(private val mob: T, private val goal: MobGoal<T>) : Goal<T> {
    private val key = goal.goalKey
    private val types = EnumSet.copyOf(goal.types)
    private var failed = false

    override fun shouldActivate(): Boolean = !failed && guarded("activateWhen", false) { goal.activate(mob) }

    override fun shouldStayActive(): Boolean {
        val condition = goal.stayActive ?: return shouldActivate()
        return !failed && guarded("stayActiveWhile", false) { condition(mob) }
    }

    override fun start() = guarded("onStart", Unit) { goal.start(mob) }

    override fun tick() = guarded("onTick", Unit) { goal.tick(mob) }

    override fun stop() = guarded("onStop", Unit) { goal.stop(mob) }

    override fun getKey(): GoalKey<T> = key

    override fun getTypes(): EnumSet<GoalType> = EnumSet.copyOf(types)

    // An exception escaping a goal would fail the whole entity tick, which Paper reports as a crash.
    private inline fun <R> guarded(callback: String, otherwise: R, block: () -> R): R = try {
        block()
    } catch (failure: Exception) {
        failed = true
        mob.server.logger.log(
            Level.WARNING,
            "Goal ${goal.key}'s $callback failed for ${mob.type.key} ${mob.uniqueId}; it is off for this mob.",
            failure,
        )
        otherwise
    }
}
