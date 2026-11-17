package studio.sculk.entity.testing

import org.bukkit.Location
import org.bukkit.entity.Entity
import studio.sculk.ResourceScope
import studio.sculk.SculkResult
import studio.sculk.annotation.SculkExperimental
import studio.sculk.entity.CLOSED_BY_HANDLE
import studio.sculk.entity.Entities
import studio.sculk.entity.EntityHandle
import studio.sculk.entity.EntityRemoval
import studio.sculk.entity.EntitySpec
import studio.sculk.entity.EntityState
import studio.sculk.entity.Tracking
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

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

    private val tracking = Tracking(Unit)

    override val state: EntityState get() = tracking.state

    override val entity: T get() = throw UnsupportedOperationException(
        "FakeEntities has no world, so there is no entity; test it on a server.",
    )

    override val removal: EntityRemoval? get() = tracking.removal

    override suspend fun awaitEnd(): EntityRemoval? = tracking.awaitEnd()

    override suspend fun remove(): Boolean {
        if (state != EntityState.LOADED || !tracking.removed(CLOSED_BY_HANDLE)) return false
        ended()
        return true
    }

    override fun close() {
        val ended = if (spec.persistent) tracking.released() else tracking.removed(CLOSED_BY_HANDLE)
        if (ended) ended()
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
        if (tracking.removed(removal)) ended()
    }

    override fun toString(): String = "FakeEntityHandle(${spec.type.simpleName} $id, $state)"

    private fun ended() {
        onEnd(this)
        scope.release(this)
    }
}
