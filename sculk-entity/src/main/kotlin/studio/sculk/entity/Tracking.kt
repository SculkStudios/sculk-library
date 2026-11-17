package studio.sculk.entity

import kotlinx.coroutines.CompletableDeferred

/**
 * Where a handle's entity is, as a state machine that ends exactly once. Transitions arrive from
 * the entity's own thread (loads, unloads, removals) and from any thread (closing), so every one
 * is serialised on a lock and the fields are volatile for readers on other threads.
 */
internal class Tracking<E : Any>(initial: E, private val onEnd: () -> Unit = {}) {
    private val lock = Any()
    private val end = CompletableDeferred<EntityRemoval?>()
    private var ended = false

    @Volatile var entity: E? = initial
        private set

    @Volatile var state: EntityState = EntityState.LOADED
        private set

    @Volatile var removal: EntityRemoval? = null
        private set

    val isEnded: Boolean get() = synchronized(lock) { ended }

    /** The entity is in the world again as [current]; false, changing nothing, once ended. */
    fun loaded(current: E): Boolean = synchronized(lock) {
        if (ended) return false
        entity = current
        state = EntityState.LOADED
        true
    }

    /** The entity was saved with a chunk that unloaded; false once ended. */
    fun unloaded(): Boolean = synchronized(lock) {
        if (ended) return false
        entity = null
        state = EntityState.UNLOADED
        true
    }

    /** The entity is gone for good; true only for the call that ended the tracking. */
    fun removed(why: EntityRemoval): Boolean = finish(EntityState.REMOVED, why)

    /** The handle stopped following an entity that stays in the world; true only for the call that ended the tracking. */
    fun released(): Boolean = finish(EntityState.RELEASED, null)

    suspend fun awaitEnd(): EntityRemoval? = end.await()

    // onEnd runs before waiters wake, and both outside the lock: a waiter may resume inline in
    // complete() and must find the handle already forgotten.
    private fun finish(final: EntityState, why: EntityRemoval?): Boolean {
        synchronized(lock) {
            if (ended) return false
            ended = true
            entity = null
            state = final
            removal = why
        }
        onEnd()
        end.complete(why)
        return true
    }
}

/** How a server removal reads to a handle. Matched by name: Bukkit may add causes, and a name is stable where an ordinal is not. */
internal fun removalOf(cause: String): EntityRemoval {
    val reason = when (cause) {
        "DEATH" -> EntityRemoval.Reason.DIED
        "DESPAWN" -> EntityRemoval.Reason.DESPAWNED
        "UNLOAD" -> EntityRemoval.Reason.UNLOADED
        "TRANSFORMATION" -> EntityRemoval.Reason.TRANSFORMED
        "MERGE" -> EntityRemoval.Reason.MERGED
        "PLUGIN", "DISCARD" -> EntityRemoval.Reason.REMOVED
        else -> EntityRemoval.Reason.OTHER
    }
    return EntityRemoval(reason, cause)
}

/** The removal a handle reports for its own close or remove. */
internal val CLOSED_BY_HANDLE: EntityRemoval = EntityRemoval(EntityRemoval.Reason.CLOSED, "removed through its handle")
