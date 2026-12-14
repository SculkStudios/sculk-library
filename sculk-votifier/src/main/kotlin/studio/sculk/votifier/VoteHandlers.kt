package studio.sculk.votifier

import studio.sculk.SculkHandle
import studio.sculk.execution.SculkScope
import java.util.concurrent.CopyOnWriteArrayList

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
