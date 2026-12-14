package studio.sculk.votifier

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import studio.sculk.SculkHandle
import studio.sculk.execution.ExecutionContext
import studio.sculk.execution.SculkScope
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/**
 * The `listen` and `observe` handlers of one kind of value, each owned by a scope. Listeners run on
 * the delivering thread, in order; observers are then launched in their own scope's home context.
 * Thread-safe.
 */
internal class VoteHandlers<T> {
    private class Handler<T>(val scope: SculkScope, val listener: ((T) -> Unit)?, val observer: (suspend (T) -> Unit)?)

    private val handlers = CopyOnWriteArrayList<Handler<T>>()

    val size: Int get() = handlers.size

    fun listen(scope: SculkScope, handler: (T) -> Unit): SculkHandle = register(Handler(scope, handler, null))

    fun observe(scope: SculkScope, handler: suspend (T) -> Unit): SculkHandle = register(Handler(scope, null, handler))

    /**
     * Runs every listener, even when one throws, then launches every observer. Returns what the
     * listeners threw, for the caller to report; a failing observer goes to its scope's failure handler.
     */
    fun deliver(value: T): List<Exception> {
        val failures = ArrayList<Exception>(0)
        handlers.forEach { handler ->
            val listener = handler.listener ?: return@forEach
            try {
                listener(value)
            } catch (thrown: Exception) {
                failures += thrown
            }
        }
        handlers.forEach { handler ->
            val observer = handler.observer ?: return@forEach
            try {
                handler.scope.launch { observer(value) }
            } catch (_: IllegalStateException) {
                // Its scope closed while the value was being delivered; the handler is being removed with it.
            }
        }
        return failures
    }

    private fun register(handler: Handler<T>): SculkHandle {
        check(!handler.scope.isClosed) { "Scope '${handler.scope.name}' is closed; the handler would never run." }
        handlers += handler
        return try {
            handler.scope.resources.ownedHandle { handlers -= handler }
        } catch (closed: IllegalStateException) {
            handlers -= handler
            throw closed
        }
    }
}

/**
 * The one acknowledging handler of a receiver, owned by a scope: one because a vote has one answer.
 * [start] runs it in [ExecutionContext.Async] of its scope, as its work is a write. Thread-safe.
 */
internal class VoteAcknowledger {
    class Handler(val scope: SculkScope, val decide: suspend (Vote) -> VoteAck)

    private val current = AtomicReference<Handler?>()

    val registered: Boolean get() = current.get() != null

    fun register(scope: SculkScope, decide: suspend (Vote) -> VoteAck): SculkHandle {
        check(!scope.isClosed) { "Scope '${scope.name}' is closed; the handler would never run." }
        val handler = Handler(scope, decide)
        check(current.compareAndSet(null, handler)) {
            "An acknowledging handler is already registered; a vote has one answer, so close that handler's handle first."
        }
        return try {
            scope.resources.ownedHandle { current.compareAndSet(handler, null) }
        } catch (closed: IllegalStateException) {
            current.compareAndSet(handler, null)
            throw closed
        }
    }

    /** Starts the handler on [vote], or returns null when none is registered; cancelled at once when its scope has just closed. */
    fun start(vote: Vote): Deferred<VoteAck>? {
        val handler = current.get() ?: return null
        return try {
            handler.scope.async(handler.scope.execution.dispatcher(ExecutionContext.Async)) { handler.decide(vote) }
        } catch (_: IllegalStateException) {
            // Its scope closed after the handler was read; the handle is being removed with it, and no answer will come.
            CompletableDeferred<VoteAck>().apply { cancel() }
        }
    }
}
