@file:OptIn(SculkExperimental::class)

package studio.sculk.event

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import studio.sculk.SculkHandle
import studio.sculk.annotation.SculkExperimental
import studio.sculk.execution.SculkScope
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * When a handler stops on its own, before its scope closes: after [calls] handled events, once
 * [after] has passed, or at the first event that finds [holds] false, whichever comes first. Events
 * a filter rejects do not count as calls. A handler that expires is unregistered, exactly as if its
 * handle had been closed.
 *
 * `Expiry(calls = 1)` makes a one-shot handler; `Expiry(after = 30.seconds, holds = { game.isRunning })`
 * one that lives for a round at most.
 */
@SculkExperimental
public class Expiry(public val calls: Int? = null, public val after: Duration? = null, public val holds: (() -> Boolean)? = null) {
    init {
        require(calls == null || calls > 0) { "An expiry after $calls calls would never run the handler; use at least 1." }
        require(after == null || after.isPositive()) { "An expiry after $after would never run the handler; use a positive duration." }
    }

    override fun toString(): String = "Expiry(calls=$calls, after=$after, holds=${holds != null})"

    @SculkExperimental
    public companion object {
        /** Lives until its handle or its scope closes. */
        public val NEVER: Expiry = Expiry()
    }
}

/**
 * Runs [handler] for each [type] event that passes [filter], until [expiry] or the scope ends it.
 * [filter] runs on the firing thread before anything else and must be quick and thread-safe; on Folia
 * events fire on many regions at once. Otherwise exactly [SculkEvents.listen].
 */
@SculkExperimental
public fun <E : Any> SculkEvents.listen(
    type: KClass<E>,
    priority: EventPriority = EventPriority.NORMAL,
    includeCancelled: Boolean = false,
    filter: (E) -> Boolean = { true },
    expiry: Expiry = Expiry.NEVER,
    handler: (E) -> Unit,
): SculkHandle {
    val gate = ExpiryGate(expiry, scope)
    return gate.attach(listen(type, priority, includeCancelled) { event -> if (filter(event) && gate.admit()) handler(event) })
}

/** [listen] with [filter] and [expiry] for a reified [E]. */
@SculkExperimental
public inline fun <reified E : Any> SculkEvents.listen(
    priority: EventPriority = EventPriority.NORMAL,
    includeCancelled: Boolean = false,
    noinline filter: (E) -> Boolean = { true },
    expiry: Expiry = Expiry.NEVER,
    noinline handler: (E) -> Unit,
): SculkHandle = listen(E::class, priority, includeCancelled, filter, expiry, handler)

/**
 * Starts [handler] for each [type] event that passes [filter], until [expiry] or the scope ends it.
 * [filter] and the expiry are decided as each observer starts, so a call budget is never overspent
 * by observers starting in parallel; otherwise exactly [SculkEvents.observe].
 */
@SculkExperimental
public fun <E : Any> SculkEvents.observe(
    type: KClass<E>,
    includeCancelled: Boolean = false,
    filter: (E) -> Boolean = { true },
    expiry: Expiry = Expiry.NEVER,
    handler: suspend (E) -> Unit,
): SculkHandle {
    val gate = ExpiryGate(expiry, scope)
    return gate.attach(observe(type, includeCancelled) { event -> if (filter(event) && gate.admit()) handler(event) })
}

/** [observe] with [filter] and [expiry] for a reified [E]. */
@SculkExperimental
public inline fun <reified E : Any> SculkEvents.observe(
    includeCancelled: Boolean = false,
    noinline filter: (E) -> Boolean = { true },
    expiry: Expiry = Expiry.NEVER,
    noinline handler: suspend (E) -> Unit,
): SculkHandle = observe(E::class, includeCancelled, filter, expiry, handler)

/**
 * Counts calls, keeps the deadline and closes the handler it guards when the [expiry] is reached.
 * Thread-safe: events may reach [admit] from several region threads at once.
 */
internal class ExpiryGate(private val expiry: Expiry, scope: SculkScope) {
    private val calls = AtomicInteger()
    private val deadline = expiry.after?.let { TimeSource.Monotonic.markNow() + it }
    private val timer: Job? = expiry.after?.let { after -> scope.launch { delay(after) }.also { it.invokeOnCompletion { expire() } } }

    @Volatile
    private var handle: SculkHandle? = null

    @Volatile
    private var expired = false

    /** True when this event may run the handler; false, and expired, once the expiry is reached. */
    fun admit(): Boolean {
        if (expired) return false
        if (deadline?.hasPassedNow() == true || expiry.holds?.invoke() == false) {
            expire()
            return false
        }
        val limit = expiry.calls ?: return true
        val call = calls.incrementAndGet()
        if (call >= limit) expire()
        return call <= limit
    }

    /** Remembers the registration's handle; closes it at once if the expiry came while it was being registered. */
    fun attach(registration: SculkHandle): SculkHandle {
        handle = registration
        if (expired) registration.close()
        return SculkHandle.once {
            timer?.cancel()
            registration.close()
        }
    }

    private fun expire() {
        expired = true
        timer?.cancel()
        handle?.close()
    }
}
