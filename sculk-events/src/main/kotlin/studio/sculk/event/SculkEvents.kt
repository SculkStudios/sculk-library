package studio.sculk.event

import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.annotation.SculkStable
import studio.sculk.diagnostics.HandlerSnapshot
import studio.sculk.execution.SculkScope
import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Event handlers in three kinds, told apart by the API rather than by documentation:
 *
 * - [listen]: a plain function on the thread firing the event; it may cancel or change the event.
 * - [observe]: a suspending function started after every decision is made, in the event's
 *   execution context; it sees the outcome and cannot change it.
 * - [AwaitableEvents.await]: suspending and able to set the result, offered only where the
 *   platform genuinely waits for the handler.
 *
 * A handler that throws is reported with the event type and never stops the others. Every
 * handler is owned by the scope it was registered from and ends with it.
 *
 * Code that takes a `SculkEvents` or `AwaitableEvents` is tested with a [LocalEventBus], firing the
 * events the code listens for.
 */
@SculkStable
public interface SculkEvents {
    /**
     * The scope every handler registered here belongs to; closing it unregisters them. Filtered,
     * expiring and one-shot handlers schedule their timers in it.
     */
    @SculkExperimental
    public val scope: SculkScope

    /** The handlers registered and not yet unregistered, for diagnostics and leak tests; in development mode each says where it was registered. */
    @SculkExperimental
    public fun handlers(): List<HandlerSnapshot> = emptyList()

    /**
     * Runs [handler] synchronously, on the thread firing the event, each time [type] fires; it may cancel
     * or change the event. Cancelled events are skipped unless [includeCancelled] is set. Closing the
     * handle unregisters it.
     */
    public fun <E : Any> listen(
        type: KClass<E>,
        priority: EventPriority = EventPriority.NORMAL,
        includeCancelled: Boolean = false,
        handler: (E) -> Unit,
    ): SculkHandle

    /**
     * Starts [handler] after [type] has been decided, for work that follows from an event without
     * deciding it: saving, logging, rewards. Skips events that were cancelled unless
     * [includeCancelled] is set. It runs in the event's execution context and cannot change the event;
     * closing the handle unregisters it.
     */
    public fun <E : Any> observe(type: KClass<E>, includeCancelled: Boolean = false, handler: suspend (E) -> Unit): SculkHandle

    /**
     * Fires [event], one the plugin defines, to every handler on the server, other plugins' included, and
     * suspends until the handlers that decide it have run. Returns false when one cancelled it and true
     * otherwise: always true for an event that cannot be cancelled.
     *
     * The platform decides where it fires. On Paper, Folia and Canvas a synchronous Bukkit event fires in
     * its owner's context, the player's or entity's thread for their events, the block's region for block
     * events, the global thread for any other, inline when the caller already owns it; an asynchronous one
     * (constructed with `isAsync = true`) fires on Async, never on a tick thread, where Paper refuses it.
     * On Velocity it goes through the proxy's event manager, and a denied result counts as cancelled.
     * A [LocalEventBus] fires it to its own handlers. An implementation that cannot fire events throws
     * [UnsupportedOperationException].
     */
    @SculkExperimental
    public suspend fun call(event: Any): Boolean =
        throw UnsupportedOperationException("${this::class.simpleName} cannot fire events; fire them through the runtime's events.")
}

/** Events whose firer waits for handlers to finish, so a suspending handler may still decide them. */
@SculkStable
public interface AwaitableEvents {
    /**
     * Runs [handler] and waits for it, at most [timeout]; past that the event continues as
     * if the handler had not answered, and the timeout is reported.
     */
    public fun <E : Any> await(
        type: KClass<E>,
        priority: EventPriority = EventPriority.NORMAL,
        timeout: Duration = DEFAULT_TIMEOUT,
        handler: suspend (E) -> Unit,
    ): SculkHandle

    @SculkStable
    public companion object {
        /** Long enough for a database round trip, short enough that a stuck handler cannot hold a login. */
        public val DEFAULT_TIMEOUT: Duration = 5.seconds
    }
}

/** When a handler runs relative to others for the same event; [MONITOR] handlers must not change it. */
@SculkStable
public enum class EventPriority {
    LOWEST,
    LOW,
    NORMAL,
    HIGH,
    HIGHEST,
    MONITOR,
}

/** Runs [handler] for every [E] on the thread firing it, as [SculkEvents.listen] does; closing the handle unregisters it. */
@SculkStable
public inline fun <reified E : Any> SculkEvents.listen(
    priority: EventPriority = EventPriority.NORMAL,
    includeCancelled: Boolean = false,
    noinline handler: (E) -> Unit,
): SculkHandle = listen(E::class, priority, includeCancelled, handler)

/** Starts [handler] after each [E] is decided, as [SculkEvents.observe] does; closing the handle unregisters it. */
@SculkStable
public inline fun <reified E : Any> SculkEvents.observe(
    includeCancelled: Boolean = false,
    noinline handler: suspend (E) -> Unit,
): SculkHandle = observe(E::class, includeCancelled, handler)

/**
 * Runs [handler] for every [E] and lets the event wait for it, at most the timeout, as
 * [AwaitableEvents.await] does; closing the handle unregisters it.
 */
@SculkStable
public inline fun <reified E : Any> AwaitableEvents.await(
    priority: EventPriority = EventPriority.NORMAL,
    timeout: Duration = AwaitableEvents.DEFAULT_TIMEOUT,
    noinline handler: suspend (E) -> Unit,
): SculkHandle = await(E::class, priority, timeout, handler)

/** An event Sculk or a plugin defines and fires itself, which a handler can cancel. */
@SculkStable
public interface Cancellable {
    public var isCancelled: Boolean
}
