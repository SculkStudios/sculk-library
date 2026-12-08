@file:OptIn(SculkExperimental::class)

package studio.sculk.event

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import studio.sculk.annotation.SculkExperimental
import kotlin.reflect.KClass
import kotlin.time.Duration

/**
 * Suspends until the next [type] event that passes [filter] and returns it, or null after [timeout]
 * or when [SculkEvents.scope] closes first. Sees the event at [priority], by default [EventPriority.MONITOR]
 * when every decision is final, and skips cancelled events unless [includeCancelled].
 *
 * The handler is registered when the call starts and gone when it returns, however it returns, so
 * a waiter cancelled with its coroutine leaves nothing behind. The caller resumes in its own context,
 * not on the thread that fired the event. [filter] runs on the firing thread and must be thread-safe.
 *
 * ```kotlin
 * val reply = events.next<AsyncChatEvent>(30.seconds) { it.player == player } ?: return
 * ```
 */
@SculkExperimental
public suspend fun <E : Any> SculkEvents.next(
    type: KClass<E>,
    timeout: Duration,
    priority: EventPriority = EventPriority.MONITOR,
    includeCancelled: Boolean = false,
    filter: (E) -> Boolean = { true },
): E? {
    if (scope.isClosed) return null
    val result = CompletableDeferred<E?>()
    val registration = listen(type, priority, includeCancelled) { event ->
        if (!result.isCompleted &&
            filter(event)
        ) {
            result.complete(event)
        }
    }
    val scopeClosed = scope.resources.onClose { result.complete(null) }
    try {
        return withTimeoutOrNull(timeout) { result.await() }
    } finally {
        registration.close()
        scopeClosed.close()
    }
}

/** [next] for a reified [E]. */
@SculkExperimental
public suspend inline fun <reified E : Any> SculkEvents.next(
    timeout: Duration,
    priority: EventPriority = EventPriority.MONITOR,
    includeCancelled: Boolean = false,
    noinline filter: (E) -> Boolean = { true },
): E? = next(E::class, timeout, priority, includeCancelled, filter)
