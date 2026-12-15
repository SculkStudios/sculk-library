package studio.sculk.resourcepack

import java.util.UUID

/** Each offer or removal owns its place until another operation takes that id, including while dispatch is pending. */
internal class PackOperations(
    private val active: () -> Boolean,
    private val dispatch: (() -> Unit) -> Unit,
    private val send: (Attempt) -> Unit,
    private val remove: (UUID) -> Unit,
) {
    private class Operation(val attempt: Attempt, val removal: Boolean)

    private val latest = LinkedHashMap<UUID, Operation>()
    private val delivery = Any()
    private var closed = false

    val attempts: List<Attempt> get() = synchronized(latest) { latest.values.map { it.attempt } }

    fun attempt(id: UUID): Attempt? = synchronized(latest) { latest[id]?.attempt }

    fun offer(pack: PackDescriptor, now: Boolean = false): Attempt {
        val attempt = Attempt(pack)
        val operation = Operation(attempt, false)
        val previous = synchronized(latest) {
            if (closed || !active()) return attempt.also { it.advance(PackState.DISCONNECTED) }
            latest.put(pack.id, operation)
        }
        previous?.attempt?.advance(PackState.DISCARDED)
        if (now) deliver(operation) else dispatch { deliver(operation) }
        return attempt
    }

    fun remove(id: UUID): Boolean {
        val operation = synchronized(latest) {
            if (closed || !active()) return false
            val attempt = latest[id]?.attempt ?: return false
            Operation(attempt, true).also { latest[id] = it }
        }
        operation.attempt.advance(PackState.REMOVED)
        dispatch { deliver(operation) }
        return true
    }

    // Configuration audiences can be called from multiple threads. Never hold the records lock across an audience call.
    private fun deliver(operation: Operation) {
        val id = operation.attempt.pack.id
        synchronized(delivery) {
            if (!active() || synchronized(latest) { closed || latest[id] !== operation }) return
            if (operation.removal) remove.invoke(id) else send(operation.attempt)
        }
    }

    fun end(state: PackState) {
        val ending = synchronized(latest) {
            closed = true
            latest.values.map { it.attempt }
        }
        ending.forEach { it.advance(state) }
    }
}
