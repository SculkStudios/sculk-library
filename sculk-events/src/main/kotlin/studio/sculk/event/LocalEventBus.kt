@file:OptIn(SculkExperimental::class)

package studio.sculk.event

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.diagnostics.HandlerSnapshot
import studio.sculk.execution.SculkScope
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.reflect.KClass
import kotlin.time.Duration

/**
 * Events a plugin or a Sculk module defines and fires itself. Because the firer is a coroutine that
 * waits, every handler kind is available: [listen] and [await] handlers run one after another in
 * priority order, then [observe] handlers start in the firer's context.
 *
 * A handler registered for a type also receives its subtypes. Handlers belong to [scope]; once it, or a
 * scope above it, begins to close, none is called or registered any more. An event is cancelled when it is a [Cancellable] or a Bukkit
 * `org.bukkit.event.Cancellable` that a handler cancelled, or a Velocity `ResultedEvent` whose result
 * is set and not allowed, so Paper and Velocity code tested here sees what the server decides.
 * Thread-safe.
 */
@SculkStable
public class LocalEventBus(
    @property:SculkExperimental override val scope: SculkScope,
    private val onFailure: (event: KClass<*>, failure: Throwable) -> Unit,
) : SculkEvents,
    AwaitableEvents {
    private sealed class Handler(val type: KClass<*>, val priority: EventPriority, val includeCancelled: Boolean, val order: Long) {
        class Immediate(type: KClass<*>, priority: EventPriority, includeCancelled: Boolean, order: Long, val run: (Any) -> Unit) :
            Handler(type, priority, includeCancelled, order)

        class Awaited(type: KClass<*>, priority: EventPriority, order: Long, val timeout: Duration, val run: suspend (Any) -> Unit) :
            Handler(type, priority, includeCancelled = false, order)

        class Observer(type: KClass<*>, includeCancelled: Boolean, order: Long, val run: suspend (Any) -> Unit) :
            Handler(type, EventPriority.MONITOR, includeCancelled, order)
    }

    private val handlers: MutableList<Handler> = CopyOnWriteArrayList()
    private val sequence = AtomicLong()

    override fun <E : Any> listen(type: KClass<E>, priority: EventPriority, includeCancelled: Boolean, handler: (E) -> Unit): SculkHandle {
        // fire passes a handler only events its type accepts.
        @Suppress("UNCHECKED_CAST")
        return add(Handler.Immediate(type, priority, includeCancelled, sequence.getAndIncrement(), handler as (Any) -> Unit))
    }

    override fun <E : Any> observe(type: KClass<E>, includeCancelled: Boolean, handler: suspend (E) -> Unit): SculkHandle {
        // fire passes a handler only events its type accepts.
        @Suppress("UNCHECKED_CAST")
        return add(Handler.Observer(type, includeCancelled, sequence.getAndIncrement(), handler as suspend (Any) -> Unit))
    }

    override fun <E : Any> await(type: KClass<E>, priority: EventPriority, timeout: Duration, handler: suspend (E) -> Unit): SculkHandle {
        require(timeout.isPositive()) { "An await handler needs a positive timeout, but was $timeout." }
        // fire passes a handler only events its type accepts.
        @Suppress("UNCHECKED_CAST")
        return add(Handler.Awaited(type, priority, sequence.getAndIncrement(), timeout, handler as suspend (Any) -> Unit))
    }

    override fun handlers(): List<HandlerSnapshot> = handlers.map { handler ->
        val kind = when (handler) {
            is Handler.Immediate -> "listen"
            is Handler.Awaited -> "await"
            is Handler.Observer -> "observe"
        }
        HandlerSnapshot(handler.type.qualifiedName ?: handler.type.toString(), kind, handler.priority.name, null)
    }

    private fun add(handler: Handler): SculkHandle {
        check(!scope.isClosed) { "Scope '${scope.name}' is closed; the handler was not registered." }
        handlers += handler
        return scope.resources.ownedHandle { handlers -= handler }
    }

    /**
     * Fires [event] and returns it once every deciding handler has run, so the caller can read
     * the outcome, such as [Cancellable.isCancelled]. Observers are started and not waited for.
     */
    public suspend fun <E : Any> fire(event: E): E {
        val matching = handlers.filter { it.type.isInstance(event) }.sortedWith(compareBy(Handler::priority, Handler::order))
        for (handler in matching) {
            if (handler is Handler.Observer || scope.isClosed || skips(handler, event)) continue
            when (handler) {
                is Handler.Immediate -> report(event) { handler.run(event) }

                is Handler.Awaited -> report(event) {
                    withTimeoutOrNull(handler.timeout) { handler.run(event) }
                        ?: throw TimeoutException(
                            "A handler for ${event::class.simpleName} did not answer within ${handler.timeout}.",
                        )
                }

                is Handler.Observer -> Unit
            }
        }
        if (scope.isClosed) return event
        val home = currentCoroutineContext()[ContinuationInterceptor] ?: EmptyCoroutineContext
        // The extension rather than SculkScope.launch, which throws into the firer when the scope closes meanwhile.
        val observing: CoroutineScope = scope
        matching.filterIsInstance<Handler.Observer>().filterNot { skips(it, event) }.forEach { observer ->
            observing.launch(home) { report(event) { observer.run(event) } }
        }
        return event
    }

    /** Fires [event] as [fire] does; false when a handler cancelled it. */
    @SculkExperimental
    override suspend fun call(event: Any): Boolean = !isCancelled(fire(event))

    private fun skips(handler: Handler, event: Any): Boolean = !handler.includeCancelled && isCancelled(event)

    private fun isCancelled(event: Any): Boolean = if (event is Cancellable) event.isCancelled else PlatformCancellation.isCancelled(event)

    private inline fun report(event: Any, action: () -> Unit) {
        try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            onFailure(event::class, failure)
        }
    }
}
