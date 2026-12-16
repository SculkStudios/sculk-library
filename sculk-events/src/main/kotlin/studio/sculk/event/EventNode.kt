@file:OptIn(SculkExperimental::class)

package studio.sculk.event

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.diagnostics.HandlerSnapshot
import studio.sculk.execution.SculkScope
import kotlin.coroutines.cancellation.CancellationException
import kotlin.reflect.KClass

/**
 * A view of these events whose handlers belong to [scope] and see only the events [accepts] lets
 * through. Closing [scope], a player's session or a minigame round, unregisters every handler made
 * through the view, cancels the [observe][SculkEvents.observe] handlers still running, and leaves nothing
 * of it behind in the parent's scope; closing the parent's scope ends them too. No handler starts once [scope]
 * or one above it has begun to close, so none changes what its last saves are writing. [accepts] runs before
 * each handler, on the thread that runs it, and must be thread-safe.
 *
 * The view's [SculkEvents.scope] is [scope], so one-shot waits and expiry timers made through it
 * end with it as well. Views nest: a view of a view applies both filters.
 */
@SculkExperimental
public fun SculkEvents.node(scope: SculkScope, accepts: (Any) -> Boolean = { true }): SculkEvents = EventNode(this, scope, accepts)

private class EventNode(private val parent: SculkEvents, override val scope: SculkScope, private val accepts: (Any) -> Boolean) :
    SculkEvents {
    override fun <E : Any> listen(type: KClass<E>, priority: EventPriority, includeCancelled: Boolean, handler: (E) -> Unit): SculkHandle =
        own(parent.listen(type, priority, includeCancelled) { event -> if (admits(event)) handler(event) })

    override fun <E : Any> observe(type: KClass<E>, includeCancelled: Boolean, handler: suspend (E) -> Unit): SculkHandle =
        own(parent.observe(type, includeCancelled) { event -> if (admits(event)) whileOpen { handler(event) } })

    // [scope] is closed from the moment it, or a scope above it, begins to close: its last save may be under way.
    private fun admits(event: Any): Boolean = !scope.isClosed && accepts(event)

    /**
     * Runs [handler] as a coroutine of [scope], inside the one the parent started for it, so closing either ends it. It
     * keeps that one's context and starts at once, and its failure is thrown here, where the parent reports it.
     */
    private suspend fun whileOpen(handler: suspend () -> Unit) {
        // The extension rather than SculkScope.async, which throws when the scope closes between the check and the start.
        val owner: CoroutineScope = scope
        val running = owner.async(currentCoroutineContext().minusKey(Job), CoroutineStart.UNDISPATCHED) {
            // Started undispatched, it runs even when the scope closed just before.
            ensureActive()
            handler()
        }
        try {
            running.await()
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { running.cancelAndJoin() }
            throw cancelled
        }
    }

    // On a closed scope ownedHandle() closes the registration at once and throws, as registering on a closed scope must.
    // The resources of one that is still closing stay open until its last saves are done.
    private fun own(registration: SculkHandle): SculkHandle {
        if (scope.isClosed) {
            registration.close()
            error("Scope '${scope.name}' is closed; the handler was not registered.")
        }
        return scope.resources.ownedHandle(registration::close)
    }

    override fun handlers(): List<HandlerSnapshot> = parent.handlers()

    // Firing reaches every handler of the parent: the filter chooses what this view's handlers see, not what others hear.
    override suspend fun call(event: Any): Boolean = parent.call(event)

    override fun toString(): String = "EventNode(${scope.name} of $parent)"
}
