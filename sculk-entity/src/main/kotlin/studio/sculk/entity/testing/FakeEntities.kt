package studio.sculk.entity.testing

import kotlinx.coroutines.CompletableDeferred
import org.bukkit.Location
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Mob
import org.bukkit.entity.Player
import studio.sculk.ResourceScope
import studio.sculk.SculkFailure
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.entity.AttributeKey
import studio.sculk.entity.CLOSED_BY_HANDLE
import studio.sculk.entity.Controls
import studio.sculk.entity.Entities
import studio.sculk.entity.EntityHandle
import studio.sculk.entity.EntityRemoval
import studio.sculk.entity.EntitySpec
import studio.sculk.entity.EntityState
import studio.sculk.entity.GoalHandle
import studio.sculk.entity.MobGoal
import studio.sculk.entity.ModifierHandle
import studio.sculk.entity.ScopedModifier
import studio.sculk.entity.Seat
import studio.sculk.entity.SeatEnd
import studio.sculk.entity.Steering
import studio.sculk.entity.Tracking
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * An [Entities] for tests of code that spawns entities and reacts to them ending, without a server.
 * It records every spawn and models a handle's whole lifecycle, scopes included: the test unloads,
 * loads and removes entities through [FakeEntityHandle], and closing a scope ends its handles as
 * the real one does.
 *
 * It has no world, so it cannot model the entity itself: [FakeEntityHandle.entity] throws, and it
 * neither checks a spec's attributes and items against a registry nor the location's world. Test
 * what happens in the world on a server, as `integration-tests/entity` does. Thread-safe.
 */
@SculkExperimental
public class FakeEntities(override val scope: ResourceScope = ResourceScope.root("fake-entities")) : Entities {
    private val all = CopyOnWriteArrayList<FakeEntityHandle<*>>()
    private val live = ConcurrentHashMap<UUID, FakeEntityHandle<*>>()

    /** Every handle spawned here, ended or not, in spawn order. */
    public val spawned: List<FakeEntityHandle<*>> get() = all.toList()

    override val tracked: Collection<EntityHandle<*>> get() = live.values.toList()

    override fun handle(id: UUID): EntityHandle<*>? = live[id]

    /** Records the spawn and returns a loaded handle owned by [scope]. Throws [IllegalStateException] for a closed scope. */
    override suspend fun <T : Entity> spawn(spec: EntitySpec<T>, location: Location, scope: ResourceScope): SculkResult<EntityHandle<T>> {
        check(!scope.isClosed) { "Cannot spawn an entity into closed scope '${scope.name}'." }
        val handle = FakeEntityHandle(spec, location.clone(), scope) { live.remove(it.id, it) }
        all += handle
        live[handle.id] = handle
        scope.own(handle)
        return SculkResult.success(handle)
    }

    private val seatList = CopyOnWriteArrayList<FakeSeat>()
    private val modifierList = CopyOnWriteArrayList<FakeModifier>()

    /** Every seat made here, ended or not, in order. */
    public val seats: List<FakeSeat> get() = seatList.toList()

    /** Every modifier applied here, removed or not, in order. */
    public val modifiers: List<FakeModifier> get() = modifierList.toList()

    /**
     * Records a seat for [rider] at [at] owned by [scope]; the test ends it with [FakeSeat.endBy]. It
     * reads only the rider's UUID, and refuses, as the real one does, a rider who already sits here.
     * Throws [IllegalStateException] for a closed scope.
     */
    override suspend fun sit(rider: Player, at: Location, scope: ResourceScope): SculkResult<Seat> {
        check(!scope.isClosed) { "Cannot seat a player in closed scope '${scope.name}'." }
        if (seatList.any { it.rider == rider.uniqueId && it.end == null }) {
            return SculkFailure.InvalidInput("rider ${rider.uniqueId}", "a player who rides nothing", "one already riding")
        }
        val seat = FakeSeat(rider.uniqueId, at.clone(), scope)
        seatList += seat
        scope.own(seat)
        return SculkResult.success(seat)
    }

    /**
     * Records [modifier] on [entity]'s [attribute], owned by [scope]. It reads only the entity's UUID,
     * so it neither checks the attribute against a registry nor changes any value; the test ends it
     * with [FakeModifier.entityLeft] as a quit or removal would. Throws [IllegalStateException] for a closed scope.
     */
    override suspend fun modify(
        entity: LivingEntity,
        attribute: AttributeKey,
        modifier: ScopedModifier,
        scope: ResourceScope,
    ): SculkResult<ModifierHandle> {
        check(!scope.isClosed) { "Cannot modify an attribute for closed scope '${scope.name}'." }
        // The same key replaces the earlier modifier on that attribute, as on a server.
        modifierList.filter { it.entity == entity.uniqueId && it.attribute == attribute && it.modifier.key == modifier.key }
            .forEach(FakeModifier::entityLeft)
        val handle = FakeModifier(entity.uniqueId, attribute, modifier, scope)
        modifierList += handle
        scope.own(handle)
        return SculkResult.success(handle)
    }

    private val goalList = CopyOnWriteArrayList<FakeGoalHandle>()

    /** Every goal given here, removed or not, in order. */
    public val goals: List<FakeGoalHandle> get() = goalList.toList()

    /**
     * Records [goal] on [mob] at [priority], owned by [scope]. It reads only the mob's UUID and never
     * runs the goal's callbacks; the test ends it with [FakeGoalHandle.entityLeft] as a removal would.
     * Throws [IllegalArgumentException] for a negative priority and [IllegalStateException] for a closed scope.
     */
    override suspend fun <T : Mob> goal(mob: T, priority: Int, goal: MobGoal<in T>, scope: ResourceScope): SculkResult<GoalHandle> {
        require(priority >= 0) { "a goal's priority is 0 or more, was $priority" }
        check(!scope.isClosed) { "Cannot give a goal for closed scope '${scope.name}'." }
        // The same key replaces the earlier goal on that mob, as on a server.
        goalList.filter { it.entity == mob.uniqueId && it.goal.key == goal.key }.forEach(FakeGoalHandle::entityLeft)
        val handle = FakeGoalHandle(mob.uniqueId, goal, priority, scope)
        goalList += handle
        scope.own(handle)
        return SculkResult.success(handle)
    }

    private val controlList = CopyOnWriteArrayList<FakeControls>()

    /** Every controls handle opened here, ended or not, in order. */
    public val controls: List<FakeControls> get() = controlList.toList()

    /**
     * Records controls for [rider] owned by [scope] and hands [onChange] [Steering.NONE] at once, as a
     * player holding nothing; the test presses keys with [FakeControls.press] and ends it with
     * [FakeControls.riderLeft]. It reads only the rider's UUID. Throws [IllegalStateException] for a closed scope.
     */
    override suspend fun controls(rider: Player, scope: ResourceScope, onChange: (Steering) -> Unit): SculkResult<Controls> {
        check(!scope.isClosed) { "Cannot follow controls for closed scope '${scope.name}'." }
        val handle = FakeControls(rider.uniqueId, onChange, scope)
        controlList += handle
        scope.own(handle)
        onChange(Steering.NONE)
        return SculkResult.success(handle)
    }
}

/** Controls of [FakeEntities]: the test plays the client. */
@SculkExperimental
public class FakeControls internal constructor(
    override val rider: UUID,
    private val onChange: (Steering) -> Unit,
    private val scope: ResourceScope,
) : Controls {
    private val active = AtomicBoolean(true)

    @Volatile private var held: Steering = Steering.NONE

    override val steering: Steering get() = if (active.get()) held else Steering.NONE

    override val isActive: Boolean get() = active.get()

    /** Holds [steering] as the client would report it; delivered only when it differs from the keys held, as on a server. */
    public fun press(steering: Steering) {
        if (!active.get() || steering == held) return
        held = steering
        onChange(steering)
    }

    override fun close(): Unit = riderLeft()

    /** Ends the handle as the rider quitting would; once only. */
    public fun riderLeft() {
        if (active.compareAndSet(true, false)) scope.release(this)
    }

    override fun toString(): String = "FakeControls($rider, ${if (isActive) held else "ended"})"
}

/** A seat of [FakeEntities]. */
@SculkExperimental
public class FakeSeat internal constructor(
    override val rider: UUID,
    /** Where the seat was placed. */
    public val location: Location,
    private val scope: ResourceScope,
) : Seat {
    override val seat: UUID = UUID.randomUUID()
    private val ending = AtomicReference<SeatEnd?>()
    private val ended = CompletableDeferred<SeatEnd>()

    override val end: SeatEnd? get() = ending.get()

    override suspend fun awaitEnd(): SeatEnd = ended.await()

    override fun close(): Unit = endBy(SeatEnd.CLOSED)

    /** Ends the seat as the server would for [why], such as the rider sneaking ([SeatEnd.DISMOUNTED]); once only. */
    public fun endBy(why: SeatEnd) {
        if (!ending.compareAndSet(null, why)) return
        scope.release(this)
        ended.complete(why)
    }

    override fun toString(): String = "FakeSeat($rider, ${end ?: "seated"})"
}

/** A goal of [FakeEntities]. */
@SculkExperimental
public class FakeGoalHandle internal constructor(
    override val entity: UUID,
    override val goal: MobGoal<*>,
    override val priority: Int,
    private val scope: ResourceScope,
) : GoalHandle {
    private val active = AtomicBoolean(true)

    override val isActive: Boolean get() = active.get()

    override fun close(): Unit = entityLeft()

    /** Removes the goal as the mob leaving the world or a replacing goal would; once only. */
    public fun entityLeft() {
        if (active.compareAndSet(true, false)) scope.release(this)
    }

    override fun toString(): String = "FakeGoalHandle(${goal.key} at $priority on $entity, active=$isActive)"
}

/** A modifier of [FakeEntities]. */
@SculkExperimental
public class FakeModifier internal constructor(
    override val entity: UUID,
    override val attribute: AttributeKey,
    override val modifier: ScopedModifier,
    private val scope: ResourceScope,
) : ModifierHandle {
    private val active = AtomicBoolean(true)

    override val isActive: Boolean get() = active.get()

    override fun close(): Unit = entityLeft()

    /** Removes the modifier as a quit, a removal or a replacing modifier would; once only. */
    public fun entityLeft() {
        if (active.compareAndSet(true, false)) scope.release(this)
    }

    override fun toString(): String = "FakeModifier(${modifier.key} on $attribute of $entity, active=$isActive)"
}

/** A handle of [FakeEntities]: what the test did to its entity, and what the code under test saw. */
@SculkExperimental
public class FakeEntityHandle<T : Entity> internal constructor(
    override val spec: EntitySpec<T>,
    /** Where the entity was spawned. */
    public val location: Location,
    private val scope: ResourceScope,
    private val onEnd: (FakeEntityHandle<T>) -> Unit,
) : EntityHandle<T> {
    override val id: UUID = UUID.randomUUID()

    private val tracking = Tracking(Unit) { ended() }

    override val state: EntityState get() = tracking.state

    override val entity: T get() = throw UnsupportedOperationException(
        "FakeEntities has no world, so there is no entity; test it on a server.",
    )

    override val removal: EntityRemoval? get() = tracking.removal

    override suspend fun awaitEnd(): EntityRemoval? = tracking.awaitEnd()

    override suspend fun remove(): Boolean = state == EntityState.LOADED && tracking.removed(CLOSED_BY_HANDLE)

    override fun close() {
        if (spec.persistent) tracking.released() else tracking.removed(CLOSED_BY_HANDLE)
    }

    /** Unloads the entity with its chunk, as the server does with a persistent one; a non-persistent one is removed as [EntityRemoval.Reason.UNLOADED]. */
    public fun unload() {
        if (!spec.persistent) {
            removeBy(EntityRemoval(EntityRemoval.Reason.UNLOADED, "UNLOAD"))
            return
        }
        tracking.unloaded()
    }

    /** Loads the entity again with its chunk; does nothing once the handle ended. */
    public fun load() {
        tracking.loaded(Unit)
    }

    /** Removes the entity as the server would for [removal], such as a death. */
    public fun removeBy(removal: EntityRemoval) {
        tracking.removed(removal)
    }

    override fun toString(): String = "FakeEntityHandle(${spec.type.simpleName} $id, $state)"

    private fun ended() {
        onEnd(this)
        scope.release(this)
    }
}
